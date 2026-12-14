package ba.ribolov.billing.internal.application;

import ba.ribolov.access.model.RoleAssignment;
import ba.ribolov.billing.api.PermitCharges;
import ba.ribolov.billing.model.Obligation;
import ba.ribolov.billing.model.Obligation.Kind;
import ba.ribolov.billing.model.Obligation.State;
import ba.ribolov.billing.model.Payment;
import ba.ribolov.billing.model.Refund;
import ba.ribolov.people.model.Person;
import jakarta.persistence.EntityManager;
import jakarta.persistence.EntityNotFoundException;
import jakarta.persistence.LockModeType;
import jakarta.persistence.OptimisticLockException;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Service
@Transactional(propagation = Propagation.MANDATORY)
class PermitChargeDesk implements PermitCharges {
    private static final ZoneId BUSINESS_ZONE = ZoneId.of("Europe/Sarajevo");

    private final EntityManager em;
    private final PaymentDesk payments;
    private final Clock clock;
    PermitChargeDesk(EntityManager em, PaymentDesk payments, Clock clock) {
        this.em = em; this.payments = payments; this.clock = clock;
    }

    @Override
    public Obligation open(RoleAssignment approver, Person person, BigDecimal amount, String exemptionBasis, LocalDate dueDate) {
        var obligation = new Obligation(approver, person, amount, exemptionBasis, now(), dueDate);
        em.persist(obligation);
        em.flush();
        return obligation;
    }

    @Override
    public State lock(Obligation obligation) {
        permit(obligation);
        payments.lock(obligation);
        return obligation.state(payments.paid(obligation));
    }

    @Override
    public Map<UUID, State> states(Collection<Obligation> obligations) {
        if (obligations.isEmpty()) return Map.of();
        var paid = new HashSet<>(em.createQuery("select x.obligation.id from Payment x where x.obligation in :obligations and x.reversedAt is null",
                UUID.class).setParameter("obligations", obligations).getResultList());
        var result = new HashMap<UUID, State>();
        for (var obligation : obligations) result.put(obligation.getId(), obligation.state(paid.contains(obligation.getId())));
        return result;
    }

    @Override
    public Map<UUID, Refund.Status> refunds(Collection<Obligation> obligations) {
        if (obligations.isEmpty()) return Map.of();
        var result = new HashMap<UUID, Refund.Status>();
        // Oldest first, so that the latest refund of an obligation is the one kept.
        for (var row : em.createQuery("select x.obligation.id, f.status from Refund f join f.payment x where x.obligation in :obligations"
                + " order by f.requestedAt, f.id", Object[].class).setParameter("obligations", obligations).getResultList())
            result.put((UUID) row[0], (Refund.Status) row[1]);
        return result;
    }

    @Override
    public Settlement settlement(Obligation obligation) {
        permit(obligation);
        var recorded = em.createQuery("select x from Payment x join fetch x.recordedBy r join fetch r.user left join fetch x.reversedBy v"
                        + " left join fetch v.user where x.obligation = :obligation order by x.recordedAt, x.id", Payment.class)
                .setParameter("obligation", obligation).setMaxResults(200).getResultList();
        var refunds = em.createQuery("select f from Refund f join fetch f.requestedBy q join fetch q.user left join fetch f.decidedBy d"
                        + " left join fetch d.user left join fetch f.executedBy e left join fetch e.user where f.payment.obligation = :obligation"
                        + " order by f.requestedAt, f.id", Refund.class)
                .setParameter("obligation", obligation).setMaxResults(200).getResultList();
        boolean paid = recorded.stream().anyMatch(payment -> !payment.isReversed());
        return new Settlement(obligation.state(paid), obligation.getDueDate(), obligation.getDecisionReason(), recorded.stream()
                .map(payment -> new PaymentView(payment.getId(), payment.getMethod(), money(payment.getAmount()), payment.getCollectedOn(),
                        payment.getReference(), payment.getNote(), payment.getRecordedBy().getUser().getDisplayName(), payment.getRecordedAt(),
                        payment.getReversedAt(), name(payment.getReversedBy()), payment.getReversalReason())).toList(),
                refunds.stream().map(PermitChargeDesk::view).toList());
    }

    @Override
    public boolean record(RoleAssignment staff, Obligation obligation, UUID operationKey, RecordPayment payment) {
        permit(obligation);
        payments.lock(obligation);
        return payments.record(staff, obligation, operationKey, payment == null ? null : new PaymentDesk.Entry(payment.method(),
                payment.amount(), payment.collectedOn(), payment.reference(), payment.note()), now(), today());
    }

    @Override
    public void close(RoleAssignment staff, Obligation obligation, String reason) {
        permit(obligation);
        payments.lock(obligation);
        if (payments.paid(obligation)) throw new IllegalStateException(
                "Za ovaj zahtjev je evidentirana uplata, pa se ne može otkazati. Uplata se čuva i dozvola se može izdati.");
        obligation.closeForCancelledRequest(staff, reason, now());
        em.flush();
    }

    @Override
    public boolean refunding(Obligation obligation) {
        permit(obligation);
        return em.createQuery("select count(f) from Refund f where f.payment.obligation = :obligation and f.status <> :rejected", Long.class)
                .setParameter("obligation", obligation).setParameter("rejected", Refund.Status.REJECTED).getSingleResult() > 0;
    }

    @Override
    public RefundView refund(Obligation obligation, UUID refundId) {
        return view(find(obligation, refundId));
    }

    @Override
    public RefundView requestRefund(RoleAssignment administrator, Obligation obligation, String reason) {
        permit(obligation);
        payments.lock(obligation);
        var state = obligation.state(payments.paid(obligation));
        if (state != State.SETTLED) throw new IllegalStateException(switch (state) {
            case UNSETTLED -> "Za ovaj zahtjev nije evidentirana uplata, pa nema novca za povrat.";
            case EXEMPTED -> "Dozvola je besplatna, pa nema novca za povrat.";
            default -> "Obaveza je zatvorena i povrat se više ne evidentira.";
        });
        if (refunding(obligation))
            throw new IllegalStateException("Za ovu uplatu je povrat već zatražen ili izvršen. Osvježite pregled.");
        var payment = em.createQuery("select x from Payment x where x.obligation = :obligation and x.reversedAt is null", Payment.class)
                .setParameter("obligation", obligation).getSingleResult();
        var refund = new Refund(payment, administrator, reason, now());
        em.persist(refund);
        em.flush();
        return view(refund);
    }

    @Override
    public void approveRefund(RoleAssignment administrator, Obligation obligation, UUID refundId, Long version) {
        var refund = locked(obligation, refundId, version);
        refund.approve(administrator, now());
        em.flush();
    }

    @Override
    public void rejectRefund(RoleAssignment administrator, Obligation obligation, UUID refundId, Long version, String reason) {
        var refund = locked(obligation, refundId, version);
        refund.reject(administrator, reason, now());
        em.flush();
    }

    @Override
    public void executeRefund(RoleAssignment administrator, Obligation obligation, UUID refundId, Long version, RecordPayout payout) {
        var refund = locked(obligation, refundId, version);
        if (payout == null) throw new IllegalArgumentException("Unesite podatke o isplati.");
        var now = now();
        var method = payout.method();
        var paidOn = payout.paidOn();
        // The reference of a payout is unique like that of a payment: a voucher number within the year, a transfer at all.
        // Checked before the refund changes, so that a reference in use is named rather than refused by the database.
        if (method != null && paidOn != null) {
            var sameReference = em.createQuery("select count(f) from Refund f where f.organization = :organization and f.method = :method"
                            + " and upper(f.reference) = upper(:reference)"
                            + (method == Payment.Method.CASH ? " and f.paidOn >= :yearStart and f.paidOn < :nextYear" : ""), Long.class)
                    .setParameter("organization", obligation.getOrganization()).setParameter("method", method)
                    .setParameter("reference", Refund.reference(payout.reference()));
            if (method == Payment.Method.CASH) {
                var yearStart = paidOn.withDayOfYear(1);
                sameReference.setParameter("yearStart", yearStart).setParameter("nextYear", yearStart.plusYears(1));
            }
            if (sameReference.getSingleResult() > 0) throw new IllegalStateException(method == Payment.Method.CASH
                    ? "Isplatnica s tim brojem je već evidentirana u ovoj godini." : "Isplata s tom referencom transakcije je već evidentirana.");
        }
        refund.execute(administrator, method, paidOn, payout.reference(), now, today());
        em.flush();
        // UPL-07: the executed refund closes the obligation, so that the money returned is not owed again.
        obligation.closeForRefund(administrator, refund.getReason(), now);
        em.flush();
    }

    /** Locks the obligation and then the refund, so that the steps of one refund are taken one after the other. */
    private Refund locked(Obligation obligation, UUID refundId, Long version) {
        permit(obligation);
        payments.lock(obligation);
        var refund = find(obligation, refundId);
        // Refreshed under the lock, in case it was read earlier in this transaction.
        em.refresh(refund, LockModeType.PESSIMISTIC_WRITE);
        if (version == null || !version.equals(refund.getVersion())) throw new OptimisticLockException("Podaci su promijenjeni. Osvježite pregled.");
        return refund;
    }
    private Refund find(Obligation obligation, UUID refundId) {
        permit(obligation);
        if (refundId == null) throw new IllegalArgumentException("Povrat je obavezan.");
        return em.createQuery("select f from Refund f where f.id = :id and f.payment.obligation = :obligation", Refund.class)
                .setParameter("id", refundId).setParameter("obligation", obligation).getResultStream().findFirst().orElseThrow(() -> new EntityNotFoundException("Povrat nije dostupan."));
    }
    private static RefundView view(Refund refund) {
        return new RefundView(refund.getId(), refund.getVersion(), refund.getPayment().getId(), money(refund.getAmount()), refund.getStatus(),
                refund.getReason(), name(refund.getRequestedBy()), refund.getRequestedAt(), name(refund.getDecidedBy()), refund.getDecidedAt(),
                refund.getRejectionReason(), refund.getMethod(), refund.getPaidOn(), refund.getReference(), name(refund.getExecutedBy()),
                refund.getExecutedAt());
    }
    private static void permit(Obligation obligation) {
        if (Objects.requireNonNull(obligation).getKind() != Kind.PERMIT) throw new IllegalArgumentException("Obaveza nije obaveza za dozvolu.");
    }
    private static String name(RoleAssignment assignment) { return assignment == null ? null : assignment.getUser().getDisplayName(); }
    private static String money(BigDecimal amount) { return amount.setScale(2, RoundingMode.UNNECESSARY).toPlainString(); }
    private LocalDate today() { return LocalDate.ofInstant(clock.instant(), BUSINESS_ZONE); }
    private Instant now() { return clock.instant().truncatedTo(ChronoUnit.MICROS); }
}
