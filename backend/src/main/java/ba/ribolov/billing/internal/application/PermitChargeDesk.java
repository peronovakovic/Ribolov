package ba.ribolov.billing.internal.application;

import ba.ribolov.access.model.RoleAssignment;
import ba.ribolov.billing.api.PermitCharges;
import ba.ribolov.billing.model.Obligation;
import ba.ribolov.billing.model.Obligation.Kind;
import ba.ribolov.billing.model.Obligation.State;
import ba.ribolov.billing.model.Payment;
import ba.ribolov.people.model.Person;
import jakarta.persistence.EntityManager;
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
import java.util.List;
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
    public Settlement settlement(Obligation obligation) {
        permit(obligation);
        var recorded = em.createQuery("select x from Payment x join fetch x.recordedBy r join fetch r.user left join fetch x.reversedBy v"
                        + " left join fetch v.user where x.obligation = :obligation order by x.recordedAt, x.id", Payment.class)
                .setParameter("obligation", obligation).setMaxResults(200).getResultList();
        boolean paid = recorded.stream().anyMatch(payment -> !payment.isReversed());
        return new Settlement(obligation.state(paid), obligation.getDueDate(), obligation.getDecisionReason(), recorded.stream()
                .map(payment -> new PaymentView(payment.getId(), payment.getMethod(), money(payment.getAmount()), payment.getCollectedOn(),
                        payment.getReference(), payment.getNote(), payment.getRecordedBy().getUser().getDisplayName(), payment.getRecordedAt(),
                        payment.getReversedAt(), payment.getReversedBy() == null ? null : payment.getReversedBy().getUser().getDisplayName(),
                        payment.getReversalReason())).toList());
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

    private static void permit(Obligation obligation) {
        if (Objects.requireNonNull(obligation).getKind() != Kind.PERMIT) throw new IllegalArgumentException("Obaveza nije obaveza za dozvolu.");
    }
    private static String money(BigDecimal amount) { return amount.setScale(2, RoundingMode.UNNECESSARY).toPlainString(); }
    private LocalDate today() { return LocalDate.ofInstant(clock.instant(), BUSINESS_ZONE); }
    private Instant now() { return clock.instant().truncatedTo(ChronoUnit.MICROS); }
}
