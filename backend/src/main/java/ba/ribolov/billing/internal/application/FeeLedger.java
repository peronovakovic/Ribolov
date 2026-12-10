package ba.ribolov.billing.internal.application;

import ba.ribolov.access.api.OperationalAccess;
import ba.ribolov.access.api.Role;
import ba.ribolov.access.model.RoleAssignment;
import ba.ribolov.billing.internal.domain.Obligation;
import ba.ribolov.billing.internal.domain.Obligation.Outcome;
import ba.ribolov.billing.internal.domain.Obligation.State;
import ba.ribolov.billing.internal.domain.Payment;
import ba.ribolov.membership.api.MembershipApproved;
import ba.ribolov.membership.model.Membership;
import ba.ribolov.membership.model.MembershipStatus;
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
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.springframework.context.event.EventListener;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * The membership fee of an association. Approving a membership request opens its obligation; staff
 * record the full payment; the administrator reverses a wrongly entered payment and exempts a member
 * or closes an obligation, always with a reason.
 */
@Service
@Transactional
public class FeeLedger {
    private static final Set<Role> STAFF = Set.of(Role.ASSOCIATION_ADMIN, Role.OPERATOR);
    /** Due dates and the day of collection are business dates, not dates of the server's zone. */
    private static final ZoneId BUSINESS_ZONE = ZoneId.of("Europe/Sarajevo");
    private static final String ACTIVE_PAYMENT = "select x.id from Payment x where x.obligation = o and x.reversedAt is null";

    public record PersonView(UUID id, String firstName, String lastName, LocalDate birthDate) {}
    /** The period is [startDate, endDate). */
    public record MembershipView(UUID id, String category, LocalDate startDate, LocalDate endDate, MembershipStatus status) {}
    /**
     * {@code amount} is in BAM. {@code overdue} means unsettled after the due date. {@code activeMembership} means
     * that today the membership is approved, its period runs and the fee is paid or the member is exempted.
     */
    public record View(UUID id, Long version, PersonView person, MembershipView membership, String amount, LocalDate dueDate,
                       State state, boolean overdue, boolean exemptionAllowed, boolean activeMembership) {}
    public record PaymentView(UUID id, Long version, Payment.Method method, String amount, LocalDate collectedOn, String reference,
                              String note, String recordedBy, Role recordedByRole, Instant recordedAt, Instant reversedAt,
                              String reversedBy, String reversalReason) {}
    /** The decision fields are null unless the administrator exempted the member or closed the obligation. */
    public record Details(View obligation, Instant createdAt, Instant decidedAt, String decidedBy, String decisionReason,
                          List<PaymentView> payments) {}
    public record Page<T>(List<T> items, int page, boolean hasNext) {}
    public record RecordPayment(Payment.Method method, String amount, LocalDate collectedOn, String reference, String note) {}
    /** {@code repeated} means that the operation key was already used for this payment and nothing new was written. */
    public record Recorded(Details details, boolean repeated) {}
    /** {@code version} is the version of the payment. */
    public record Reverse(Long version, String reason) {}
    /** {@code version} is the version of the obligation. */
    public record Decide(Long version, String reason) {}

    private final EntityManager em;
    private final OperationalAccess access;
    private final Clock clock;
    public FeeLedger(EntityManager em, OperationalAccess access, Clock clock) {
        this.em = em; this.access = access; this.clock = clock;
    }

    /** Opens the obligation in the transaction that approves the request, so neither exists without the other. */
    @EventListener
    @Transactional(propagation = Propagation.MANDATORY)
    public void open(MembershipApproved approval) {
        var membership = em.find(Membership.class, approval.membershipId());
        if (membership == null) throw new EntityNotFoundException("Članstvo nije dostupno.");
        long opened = em.createQuery("select count(o) from Obligation o where o.membership = :membership", Long.class)
                .setParameter("membership", membership).getSingleResult();
        if (opened > 0) return;
        em.persist(new Obligation(membership, approval.approvedAt(), LocalDate.ofInstant(approval.approvedAt(), BUSINESS_ZONE)));
        em.flush();
    }

    @Transactional(readOnly = true)
    public Page<View> list(OperationalAccess.Caller caller, UUID contextId, String search, State state, UUID membershipId, int page) {
        var context = access.require(caller, contextId, STAFF);
        if (page < 0 || page > 10000) throw new IllegalArgumentException("Neispravna stranica.");
        // Every word must occur in the person's name, in any order.
        var terms = Arrays.stream(Person.normalize(search).split(" ")).filter(term -> !term.isEmpty()).limit(5).toList();
        var jpql = new StringBuilder("select o from Obligation o join fetch o.membership m join fetch m.person p join fetch m.category"
                + " where o.organization = :organization");
        if (membershipId != null) jpql.append(" and m.id = :membership");
        if (state != null) jpql.append(switch (state) {
            case UNSETTLED -> " and o.outcome is null and not exists (" + ACTIVE_PAYMENT + ")";
            case SETTLED -> " and o.outcome is null and exists (" + ACTIVE_PAYMENT + ")";
            case EXEMPTED, CLOSED -> " and o.outcome = :outcome";
        });
        for (int i = 0; i < terms.size(); i++) jpql.append(" and p.normalizedName like :term").append(i);
        var query = em.createQuery(jpql + " order by p.lastName, p.firstName, m.startDate desc, o.id", Obligation.class)
                .setParameter("organization", context.getOrganization()).setFirstResult(page * 50).setMaxResults(51);
        if (membershipId != null) query.setParameter("membership", membershipId);
        if (state == State.EXEMPTED || state == State.CLOSED) query.setParameter("outcome", Outcome.valueOf(state.name()));
        for (int i = 0; i < terms.size(); i++) query.setParameter("term" + i, "%" + terms.get(i) + "%");
        var obligations = query.getResultList();
        var shown = obligations.stream().limit(50).toList();
        var paid = shown.isEmpty() ? Set.<UUID>of() : new HashSet<>(em.createQuery(
                        "select x.obligation.id from Payment x where x.obligation in :obligations and x.reversedAt is null", UUID.class)
                .setParameter("obligations", shown).getResultList());
        var today = today();
        return new Page<>(shown.stream().map(o -> view(o, paid.contains(o.getId()), today)).toList(), page, obligations.size() > 50);
    }

    @Transactional(readOnly = true)
    public Details get(OperationalAccess.Caller caller, UUID contextId, UUID id) {
        var context = access.require(caller, contextId, STAFF);
        if (id == null) throw new IllegalArgumentException("Članarina je obavezna.");
        var obligation = em.createQuery("select o from Obligation o where o.id = :id and o.organization = :organization", Obligation.class)
                .setParameter("id", id).setParameter("organization", context.getOrganization())
                .getResultStream().findFirst().orElseThrow(() -> new EntityNotFoundException("Članarina nije dostupna."));
        return details(obligation);
    }

    /**
     * Records the full payment of an unsettled obligation. The operation key is chosen by the client for one
     * submission: repeating it with the same data returns the payment already recorded, with other data it is refused.
     */
    public Recorded record(OperationalAccess.Caller caller, UUID contextId, UUID obligationId, UUID operationKey, RecordPayment request) {
        var context = access.require(caller, contextId, STAFF);
        if (operationKey == null) throw new IllegalArgumentException("Nedostaje ključ operacije.");
        if (request == null) throw new IllegalArgumentException("Unesite podatke o uplati.");
        // Locked before anything is read, so two submissions for one obligation are decided one after the other.
        var obligation = lockOwn(context, obligationId);
        var repeated = em.createQuery("select x from Payment x where x.organization = :organization and x.operationKey = :key", Payment.class)
                .setParameter("organization", context.getOrganization()).setParameter("key", operationKey).getResultStream().findFirst();
        if (repeated.isPresent()) {
            if (!repeated.get().sameAs(obligation, request.method(), request.amount(), request.collectedOn(), request.reference(), request.note()))
                throw new IllegalStateException("Ovaj ključ operacije je već upotrijebljen za drugu uplatu. Osvježite pregled i unesite uplatu ponovo.");
            return new Recorded(details(obligation), true);
        }
        var state = obligation.state(paid(obligation));
        if (state != State.UNSETTLED) throw new IllegalStateException(switch (state) {
            case SETTLED -> "Članarina je već plaćena. Osvježite pregled.";
            case EXEMPTED -> "Član je oslobođen plaćanja ove članarine.";
            default -> "Obaveza je zatvorena i uplata se više ne očekuje.";
        });
        var payment = new Payment(obligation, context, operationKey, request.method(), request.amount(), request.collectedOn(),
                request.reference(), request.note(), now(), today());
        var sameReference = em.createQuery("select count(x) from Payment x where x.organization = :organization and x.method = :method"
                        + " and upper(x.reference) = upper(:reference) and x.reversedAt is null"
                        + (payment.getMethod() == Payment.Method.CASH ? " and x.collectedOn >= :yearStart and x.collectedOn < :nextYear" : ""), Long.class)
                .setParameter("organization", context.getOrganization()).setParameter("method", payment.getMethod())
                .setParameter("reference", payment.getReference());
        if (payment.getMethod() == Payment.Method.CASH) {
            var yearStart = payment.getCollectedOn().withDayOfYear(1);
            sameReference.setParameter("yearStart", yearStart).setParameter("nextYear", yearStart.plusYears(1));
        }
        if (sameReference.getSingleResult() > 0) throw new IllegalStateException(payment.getMethod() == Payment.Method.CASH
                ? "Blagajnička potvrda s tim brojem je već evidentirana u ovoj godini."
                : "Uplata s tom referencom transakcije je već evidentirana.");
        em.persist(payment);
        em.flush();
        return new Recorded(details(obligation), false);
    }

    /** Reverses a wrongly entered payment. The reversal is kept with the payment; the obligation is owed again. */
    public Details reverse(OperationalAccess.Caller caller, UUID contextId, UUID obligationId, UUID paymentId, Reverse request) {
        var context = access.require(caller, contextId, STAFF);
        if (context.getRole() != Role.ASSOCIATION_ADMIN) throw new AccessDeniedException("Uplatu stornira administrator udruženja.");
        if (request == null || paymentId == null) throw new IllegalArgumentException("Izaberite uplatu i unesite razlog.");
        var obligation = lockOwn(context, obligationId);
        var payment = em.createQuery("select x from Payment x where x.id = :id and x.obligation = :obligation", Payment.class)
                .setParameter("id", paymentId).setParameter("obligation", obligation)
                .getResultStream().findFirst().orElseThrow(() -> new EntityNotFoundException("Uplata nije dostupna."));
        version(request.version(), payment.getVersion());
        payment.reverse(context, request.reason(), now());
        em.flush();
        return details(obligation);
    }

    /** Exempts a member of a category that allows it from paying this fee. */
    public Details exempt(OperationalAccess.Caller caller, UUID contextId, UUID id, Decide request) {
        return decide(caller, contextId, id, request, Outcome.EXEMPTED);
    }

    /** Closes an obligation whose payment is no longer expected, for example after the membership ended. */
    public Details close(OperationalAccess.Caller caller, UUID contextId, UUID id, Decide request) {
        return decide(caller, contextId, id, request, Outcome.CLOSED);
    }

    private Details decide(OperationalAccess.Caller caller, UUID contextId, UUID id, Decide request, Outcome outcome) {
        var context = access.require(caller, contextId, STAFF);
        if (context.getRole() != Role.ASSOCIATION_ADMIN) throw new AccessDeniedException(outcome == Outcome.EXEMPTED
                ? "Oslobađanje od plaćanja odobrava administrator udruženja." : "Obavezu zatvara administrator udruženja.");
        if (request == null) throw new IllegalArgumentException("Unesite razlog.");
        var obligation = lockOwn(context, id);
        version(request.version(), obligation.getVersion());
        if (paid(obligation)) throw new IllegalStateException(
                "Članarina je plaćena. Ako je uplata pogrešno unesena, administrator je prvo stornira.");
        obligation.decide(outcome, context, request.reason(), now());
        em.flush();
        return details(obligation);
    }

    /** An obligation of another association is reported exactly like a missing one. */
    private Obligation lockOwn(RoleAssignment context, UUID id) {
        if (id == null) throw new IllegalArgumentException("Članarina je obavezna.");
        return em.createQuery("select o from Obligation o where o.id = :id and o.organization = :organization", Obligation.class)
                .setParameter("id", id).setParameter("organization", context.getOrganization())
                .setLockMode(LockModeType.PESSIMISTIC_WRITE)
                .getResultStream().findFirst().orElseThrow(() -> new EntityNotFoundException("Članarina nije dostupna."));
    }
    private boolean paid(Obligation obligation) {
        return em.createQuery("select count(x) from Payment x where x.obligation = :obligation and x.reversedAt is null", Long.class)
                .setParameter("obligation", obligation).getSingleResult() > 0;
    }
    private Details details(Obligation obligation) {
        var loaded = em.createQuery("select o from Obligation o join fetch o.membership m join fetch m.person join fetch m.category"
                        + " left join fetch o.decidedBy d left join fetch d.user where o = :obligation", Obligation.class)
                .setParameter("obligation", obligation).getSingleResult();
        var payments = em.createQuery("select x from Payment x join fetch x.recordedBy r join fetch r.user"
                        + " left join fetch x.reversedBy v left join fetch v.user where x.obligation = :obligation order by x.recordedAt, x.id", Payment.class)
                .setParameter("obligation", loaded).setMaxResults(200).getResultList();
        var paid = payments.stream().anyMatch(payment -> !payment.isReversed());
        var decidedBy = loaded.getDecidedBy() == null ? null : loaded.getDecidedBy().getUser().getDisplayName();
        return new Details(view(loaded, paid, today()), loaded.getCreatedAt(), loaded.getDecidedAt(), decidedBy, loaded.getDecisionReason(),
                payments.stream().map(payment -> new PaymentView(payment.getId(), payment.getVersion(), payment.getMethod(),
                        money(payment.getAmount()), payment.getCollectedOn(), payment.getReference(), payment.getNote(),
                        payment.getRecordedBy().getUser().getDisplayName(), payment.getRecordedBy().getRole(), payment.getRecordedAt(),
                        payment.getReversedAt(), payment.getReversedBy() == null ? null : payment.getReversedBy().getUser().getDisplayName(),
                        payment.getReversalReason())).toList());
    }
    private View view(Obligation obligation, boolean paid, LocalDate today) {
        var membership = obligation.getMembership();
        var person = membership.getPerson();
        var state = obligation.state(paid);
        boolean active = membership.getStatus() == MembershipStatus.APPROVED && !today.isBefore(membership.getStartDate())
                && today.isBefore(membership.getEndDate()) && (state == State.SETTLED || state == State.EXEMPTED);
        return new View(obligation.getId(), obligation.getVersion(),
                new PersonView(person.getId(), person.getFirstName(), person.getLastName(), person.getBirthDate()),
                new MembershipView(membership.getId(), membership.getCategory().getName(), membership.getStartDate(), membership.getEndDate(),
                        membership.getStatus()),
                money(obligation.getAmount()), obligation.getDueDate(), state, state == State.UNSETTLED && today.isAfter(obligation.getDueDate()),
                membership.getCategory().isExemptionAllowed(), active);
    }
    private static String money(BigDecimal amount) { return amount.setScale(2, RoundingMode.UNNECESSARY).toPlainString(); }
    private void version(Long expected, Long actual) {
        if (expected == null || !expected.equals(actual)) throw new OptimisticLockException("Podaci su promijenjeni. Osvježite pregled.");
    }
    private LocalDate today() { return LocalDate.ofInstant(clock.instant(), BUSINESS_ZONE); }
    private Instant now() { return clock.instant().truncatedTo(ChronoUnit.MICROS); }
}
