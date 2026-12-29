package ba.ribolov.permits.internal.application;

import ba.ribolov.access.api.OperationalAccess;
import ba.ribolov.access.api.Role;
import ba.ribolov.access.model.RoleAssignment;
import ba.ribolov.billing.api.PermitCharges;
import ba.ribolov.billing.model.Obligation;
import ba.ribolov.billing.model.Refund;
import ba.ribolov.people.model.IdentityStatus;
import ba.ribolov.people.model.Person;
import ba.ribolov.permits.model.Permit;
import ba.ribolov.permits.internal.domain.PermitProduct;
import ba.ribolov.permits.internal.domain.PermitRequest;
import ba.ribolov.permits.internal.application.PermitConditions.Phase;
import ba.ribolov.permits.internal.domain.PermitRequest.Channel;
import ba.ribolov.permits.internal.domain.PermitRequest.StartMode;
import ba.ribolov.permits.internal.domain.PermitRequest.Status;
import ba.ribolov.permits.internal.domain.ProductVersion;
import ba.ribolov.permits.internal.domain.ProductVersion.Duration;
import ba.ribolov.permits.internal.domain.ProductVersion.Purpose;
import jakarta.persistence.EntityManager;
import jakarta.persistence.EntityNotFoundException;
import jakarta.persistence.LockModeType;
import jakarta.persistence.OptimisticLockException;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import static ba.ribolov.permits.internal.application.PermitConditions.money;
import static ba.ribolov.permits.internal.application.PermitConditions.product;
import static ba.ribolov.permits.internal.application.PermitConditions.refuse;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Permit requests of an association and the permits issued for them (DOZ-04 to DOZ-09). Staff enter a request for a
 * person the association keeps, approve or reject it, record the payment and issue the permit. The conditions are
 * checked when the request is entered, again when it is approved and once more when the permit is issued (DOZ-07):
 * the offer, the jurisdiction over every area, fishing bans, membership when the product requires it, the identity
 * check of the person and an existing permit of the same product.
 */
@Service
@Transactional
public class PermitRequests {
    private static final Set<Role> STAFF = Set.of(Role.ASSOCIATION_ADMIN, Role.OPERATOR);
    private static final ZoneId BUSINESS_ZONE = PermitRequest.BUSINESS_ZONE;
    private static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("dd.MM.yyyy.");
    /** DOZ-06: a payment for a later start is due within 48 hours of approval, and before the permit starts. */
    private static final java.time.Duration PAYMENT_WINDOW = java.time.Duration.ofHours(48);
    private static final int PAGE = 50;
    /** The most payments without a permit shown at once; the oldest come first. */
    private static final int UNISSUED = 100;
    private static final String LATE = "Uplata je primljena poslije roka. Dozvola se ne izdaje, nego se uplata vraća.";
    private static final String REFUNDING = "Za uplatu je zatražen ili izvršen povrat, pa se dozvola ne izdaje.";

    public record PersonView(UUID id, String firstName, String lastName, LocalDate birthDate) {}
    public record AreaView(UUID id, String name) {}
    public record ProductView(UUID id, UUID versionId, String name, Purpose purpose, Duration duration, boolean membershipRequired,
                              List<AreaView> areas) {}
    /** The issued permit; the holder is the name when it was issued. The revocation is null while it is not revoked. */
    public record PermitView(UUID id, String number, String holder, Instant startsAt, Instant endsAt, Instant issuedAt, String issuedBy,
                             Instant revokedAt, String revokedBy, String revocationReason) {}
    /**
     * {@code lastDay} is included. {@code payment} is the state of the obligation, null before approval. {@code endsAt} is
     * midnight after the last day; the start of an AT_ISSUE request is set when its permit is issued.
     * {@code permitNumber} is the latest permit issued for the request and {@code permitRevoked} tells that it was revoked.
     * {@code refund} is the status of the latest refund of its payment, null without one.
     */
    public record RequestView(UUID id, Long version, PersonView person, ProductView product, Status status, StartMode startMode,
                              LocalDate firstDay, LocalDate lastDay, Instant endsAt, String amount, Obligation.State payment,
                              Instant paymentDueAt, String permitNumber, boolean permitRevoked, Refund.Status refund, Instant submittedAt,
                              Channel channel, Instant expiredAt) {}
    /**
     * {@code blockers} say why a submitted request cannot be approved, or an approved one issued, right now; they are
     * checked again on the action itself. {@code permit} is the latest permit of the request; {@code earlierPermits} are
     * those it replaced, the latest first (DOZ-12). {@code possibleDuplicates} are other people of the association with the
     * same name and date of birth, shown while the request waits for a decision; staff decide what they mean.
     */
    public record Details(RequestView request, String submittedBy, String approvedBy, Instant approvedAt, String closedBy, Instant closedAt,
                          String closeReason, String exemptionBasis, String terms, PermitCharges.Settlement settlement, PermitView permit,
                          List<PermitView> earlierPermits, List<String> blockers, IdentityStatus identityStatus,
                          List<PersonView> possibleDuplicates) {}
    /** A payment that waits for its permit: the day it was collected, whole days since, and why the permit is not issued. */
    public record Unissued(RequestView request, LocalDate paidOn, long daysWaiting, List<String> blockers) {}
    /** What a request would be, as computed from the product and the chosen days, before it is entered. */
    public record Quote(PersonView person, ProductView product, StartMode startMode, LocalDate firstDay, LocalDate lastDay, Instant endsAt,
                        String amount, String exemptionBasis, String terms) {}
    /** Business dates: {@code lastDay} for a range of days; for a calendar year permit {@code firstDay} is today or the next first of January. */
    public record Submit(UUID personId, UUID productId, LocalDate firstDay, LocalDate lastDay) {}
    public record Confirm(Long version) {}
    public record Close(Long version, String reason) {}
    public record Page<T>(List<T> items, int page, boolean hasNext) {}
    /** {@code repeated} means that the operation key repeated a payment already recorded. */
    public record Recorded(Details details, boolean repeated) {}

    private final EntityManager em;
    private final OperationalAccess access;
    private final PermitCharges charges;
    private final PermitConditions conditions;
    private final PermitNumbers numbers;
    PermitRequests(EntityManager em, OperationalAccess access, PermitCharges charges, PermitConditions conditions, PermitNumbers numbers) {
        this.em = em; this.access = access; this.charges = charges; this.conditions = conditions; this.numbers = numbers;
    }

    /** Requests of the association, the latest first, by the holder's name and status. */
    @Transactional(readOnly = true)
    public Page<RequestView> list(OperationalAccess.Caller caller, UUID contextId, String search, Status status, int page) {
        var context = access.require(caller, contextId, STAFF);
        if (page < 0 || page > 10000) throw new IllegalArgumentException("Neispravna stranica.");
        var terms = Arrays.stream(Person.normalize(search).split(" ")).filter(term -> !term.isEmpty()).limit(5).toList();
        var jpql = new StringBuilder("select r from PermitRequest r join fetch r.person p join fetch r.productVersion v join fetch v.product"
                + " left join fetch r.obligation where r.organization = :organization");
        if (status != null) jpql.append(" and r.status = :status");
        for (int i = 0; i < terms.size(); i++) jpql.append(" and p.normalizedName like :term").append(i);
        var query = em.createQuery(jpql + " order by r.submittedAt desc, r.id", PermitRequest.class)
                .setParameter("organization", context.getOrganization()).setFirstResult(page * PAGE).setMaxResults(PAGE + 1);
        if (status != null) query.setParameter("status", status);
        for (int i = 0; i < terms.size(); i++) query.setParameter("term" + i, "%" + terms.get(i) + "%");
        var found = query.getResultList();
        var shown = found.stream().limit(PAGE).toList();
        return new Page<>(views(shown), page, found.size() > PAGE);
    }

    /**
     * UPL-05: payments of the association whose permit is not issued, the oldest first, with the reason. The list is empty
     * when every payment has its permit or its refund.
     */
    @Transactional(readOnly = true)
    public List<Unissued> unissued(OperationalAccess.Caller caller, UUID contextId) {
        var context = access.require(caller, contextId, STAFF);
        var requests = em.createQuery("select r from Payment y join PermitRequest r on r.obligation = y.obligation join fetch r.person"
                        + " join fetch r.productVersion v join fetch v.product where r.organization = :organization and r.status in :open"
                        + " and y.reversedAt is null order by y.collectedOn, y.recordedAt, r.id", PermitRequest.class)
                .setParameter("organization", context.getOrganization()).setParameter("open", List.of(Status.APPROVED, Status.EXPIRED))
                .setMaxResults(UNISSUED).getResultList();
        var shown = views(requests);
        var result = new ArrayList<Unissued>();
        for (int i = 0; i < requests.size(); i++) {
            var settlement = charges.settlement(requests.get(i).getObligation());
            var paidOn = paidOn(settlement);
            result.add(new Unissued(shown.get(i), paidOn, java.time.temporal.ChronoUnit.DAYS.between(paidOn, conditions.today()),
                    List.copyOf(issueBlockers(requests.get(i), settlement))));
        }
        return result;
    }

    @Transactional(readOnly = true)
    public Details get(OperationalAccess.Caller caller, UUID contextId, UUID id) {
        var context = access.require(caller, contextId, STAFF);
        return details(own(context, id, false));
    }

    /** Computes the request without entering it, so that staff and the person see the period, the price and the terms. */
    @Transactional(readOnly = true)
    public Quote preview(OperationalAccess.Caller caller, UUID contextId, Submit request) {
        var context = access.require(caller, contextId, STAFF);
        var draft = draft(context, request);
        var version = draft.version();
        var period = draft.period();
        return new Quote(person(draft.person()), product(version), period.startMode(), period.firstDay(), period.lastDay(),
                PermitRequest.midnight(period.endDay()), money(version.getPrice()), version.getExemptionBasis(), version.getTerms());
    }

    public Details create(OperationalAccess.Caller caller, UUID contextId, Submit request) {
        var context = access.require(caller, contextId, STAFF);
        var draft = draft(context, request);
        var period = draft.period();
        var entered = new PermitRequest(context, draft.person(), draft.version(), period.startMode(), period.firstDay(),
                PermitRequest.midnight(period.endDay()), now());
        em.persist(entered);
        em.flush();
        return details(entered);
    }

    /** DOZ-06: the conditions hold, so the request is approved and owes its price; a free permit is issued at once. */
    public Details approve(OperationalAccess.Caller caller, UUID contextId, UUID id, Confirm confirm) {
        var context = access.require(caller, contextId, STAFF);
        if (confirm == null) throw new IllegalArgumentException("Potvrdite odobravanje.");
        var request = own(context, id, true);
        version(confirm.version(), request.getVersion());
        if (request.getStatus() != Status.SUBMITTED) throw new IllegalStateException("Odobrava se samo podnesen zahtjev. Osvježite pregled.");
        refuse(conditions.blockers(request, Phase.APPROVAL));
        var now = now();
        // Paid within 48 hours and before a later start; a permit starting today is paid and issued at the counter.
        Instant limit = request.getStartMode() == StartMode.ON_DATE ? request.plannedStart() : request.getEndsAt();
        Instant due = now.plus(PAYMENT_WINDOW).isBefore(limit) ? now.plus(PAYMENT_WINDOW) : limit;
        var version = request.getProductVersion();
        var obligation = charges.open(context, request.getPerson(), request.getAmount(), version.getExemptionBasis(),
                LocalDate.ofInstant(due.minusNanos(1), BUSINESS_ZONE));
        request.approve(context, obligation, due, now);
        em.flush();
        if (obligation.getOutcome() == Obligation.Outcome.EXEMPTED) issueApproved(context, request);
        return details(request);
    }

    public Details reject(OperationalAccess.Caller caller, UUID contextId, UUID id, Close close) {
        var context = access.require(caller, contextId, STAFF);
        if (close == null) throw new IllegalArgumentException("Unesite razlog.");
        var request = own(context, id, true);
        version(close.version(), request.getVersion());
        request.reject(context, close.reason(), now());
        em.flush();
        return details(request);
    }

    /** A request without a payment is cancelled; the obligation of an approved one is closed with it. */
    public Details cancel(OperationalAccess.Caller caller, UUID contextId, UUID id, Close close) {
        var context = access.require(caller, contextId, STAFF);
        if (close == null) throw new IllegalArgumentException("Unesite razlog.");
        var request = own(context, id, true);
        version(close.version(), request.getVersion());
        if (request.payable()) charges.close(context, request.getObligation(), close.reason());
        request.cancel(context, close.reason(), now());
        em.flush();
        return details(request);
    }

    /**
     * Records the full payment of an approved request, also after its term passed, because the money may have been collected
     * in time or has to be returned; repeating the operation key returns the payment already recorded. */
    public Recorded pay(OperationalAccess.Caller caller, UUID contextId, UUID id, UUID operationKey, PermitCharges.RecordPayment payment) {
        var context = access.require(caller, contextId, STAFF);
        var request = own(context, id, true);
        if (!request.payable() && request.getStatus() != Status.ISSUED)
            throw new IllegalStateException("Uplata se evidentira za odobren zahtjev.");
        boolean repeated = charges.record(context, request.getObligation(), operationKey, payment);
        return new Recorded(details(request), repeated);
    }

    /**
     * DOZ-08: issues the permit of a paid or free approved request, after checking the conditions again. Issuing a
     * request whose permit was already issued returns that permit.
     */
    public Details issue(OperationalAccess.Caller caller, UUID contextId, UUID id) {
        var context = access.require(caller, contextId, STAFF);
        var request = own(context, id, true);
        if (request.getStatus() != Status.ISSUED) issueApproved(context, request);
        return details(request);
    }

    private void issueApproved(RoleAssignment context, PermitRequest request) {
        if (!request.payable()) throw new IllegalStateException("Dozvola se izdaje za odobren zahtjev. Osvježite pregled.");
        // Locked after the request, so that a payment or a cancellation in progress is decided first.
        var state = charges.lock(request.getObligation());
        if (state != Obligation.State.SETTLED && state != Obligation.State.EXEMPTED)
            throw new IllegalStateException("Dozvola se izdaje kada je uplata evidentirana.");
        if (charges.refunding(request.getObligation())) throw new IllegalStateException(REFUNDING);
        if (request.getStatus() == Status.EXPIRED) {
            var settlement = charges.settlement(request.getObligation());
            var paidOn = paidOn(settlement);
            if (paidOn == null || paidOn.isAfter(settlement.dueDate())) throw new IllegalStateException(LATE);
        }
        refuse(conditions.blockers(request, Phase.ISSUE));
        var now = now();
        em.persist(new Permit(request, numbers.next(now), context, now));
        em.flush();
    }

    /** A person the association does not keep, or a product of another association, is reported like a missing one. */
    private PermitConditions.Draft draft(RoleAssignment context, Submit request) {
        if (request == null) throw new IllegalArgumentException("Unesite podatke o zahtjevu.");
        if (request.personId() == null) throw new IllegalArgumentException("Izaberite osobu.");
        if (request.productId() == null) throw new IllegalArgumentException("Izaberite dozvolu.");
        var person = em.createQuery("select r.person from PersonRegistration r where r.person.id = :id and r.organization = :organization",
                        Person.class).setParameter("id", request.personId()).setParameter("organization", context.getOrganization())
                .getResultStream().findFirst().orElseThrow(() -> new EntityNotFoundException("Osoba nije dostupna."));
        var product = em.createQuery("select p from PermitProduct p where p.id = :id and p.organization = :organization", PermitProduct.class)
                .setParameter("id", request.productId()).setParameter("organization", context.getOrganization())
                .getResultStream().findFirst().orElseThrow(() -> new EntityNotFoundException("Dozvola nije dostupna."));
        return conditions.draft(person, product, request.firstDay(), request.lastDay(), PermitConditions.Reader.STAFF);
    }

    /** A request of another association is reported exactly like a missing one. */
    PermitRequest own(RoleAssignment context, UUID id, boolean lock) {
        if (id == null) throw new IllegalArgumentException("Zahtjev je obavezan.");
        var query = em.createQuery("select r from PermitRequest r where r.id = :id and r.organization = :organization", PermitRequest.class)
                .setParameter("id", id).setParameter("organization", context.getOrganization());
        if (lock) query.setLockMode(LockModeType.PESSIMISTIC_WRITE);
        return query.getResultStream().findFirst().orElseThrow(() -> new EntityNotFoundException("Zahtjev nije dostupan."));
    }

    private List<RequestView> views(List<PermitRequest> requests) {
        if (requests.isEmpty()) return List.of();
        var obligations = requests.stream().map(PermitRequest::getObligation).filter(java.util.Objects::nonNull).toList();
        var states = charges.states(obligations);
        var refunds = charges.refunds(obligations);
        // The latest permit of each request: a replacement is issued after the permit it replaces.
        Map<UUID, Permit> permits = em.createQuery("select p from Permit p where p.request in :requests", Permit.class)
                .setParameter("requests", requests).getResultList().stream()
                .collect(Collectors.toMap(permit -> permit.getRequest().getId(), permit -> permit,
                        (one, other) -> one.getIssuedAt().isAfter(other.getIssuedAt()) ? one : other));
        var versions = requests.stream().map(PermitRequest::getProductVersion).distinct().toList();
        // Loads the coverage of all shown versions in one query.
        em.createQuery("select distinct v from ProductVersion v left join fetch v.areas where v in :versions", ProductVersion.class)
                .setParameter("versions", versions).getResultList();
        return requests.stream().map(request -> view(request, request.getObligation() == null ? null : states.get(request.getObligation().getId()),
                permits.get(request.getId()), request.getObligation() == null ? null : refunds.get(request.getObligation().getId()))).toList();
    }
    private RequestView view(PermitRequest request, Obligation.State payment, Permit permit, Refund.Status refund) {
        return new RequestView(request.getId(), request.getVersion(), person(request.getPerson()), product(request.getProductVersion()),
                request.getStatus(), request.getStartMode(), request.getFirstDay(), request.endDay().minusDays(1), request.getEndsAt(),
                money(request.getAmount()), payment, request.getPaymentDueAt(), permit == null ? null : permit.getNumber(),
                permit != null && permit.getRevokedAt() != null, refund, request.getSubmittedAt(), request.getChannel(), request.getExpiredAt());
    }
    Details details(PermitRequest request) {
        var settlement = request.getObligation() == null ? null : charges.settlement(request.getObligation());
        // Every permit of the request, the latest first: the one issued last and those it replaced.
        var permits = em.createQuery("select p from Permit p join fetch p.issuedBy i join fetch i.user left join fetch p.revokedBy r"
                        + " left join fetch r.user where p.request = :request order by p.issuedAt desc, p.id", Permit.class)
                .setParameter("request", request).getResultList();
        var blockers = new ArrayList<String>();
        if (request.getStatus() == Status.SUBMITTED) blockers.addAll(conditions.blockers(request, Phase.APPROVAL));
        if (request.payable()) blockers.addAll(issueBlockers(request, settlement));
        var version = request.getProductVersion();
        var refund = settlement == null || settlement.refunds().isEmpty() ? null : settlement.refunds().get(settlement.refunds().size() - 1).status();
        var view = view(request, settlement == null ? null : settlement.state(), permits.isEmpty() ? null : permits.get(0), refund);
        var shown = permits.stream().map(PermitRequests::permit).toList();
        return new Details(view, name(request.getSubmittedBy()), name(request.getApprovedBy()), request.getApprovedAt(), name(request.getClosedBy()),
                request.getClosedAt(), request.getCloseReason(), version.getExemptionBasis(), version.getTerms(), settlement,
                shown.isEmpty() ? null : shown.get(0), shown.isEmpty() ? List.of() : shown.subList(1, shown.size()), List.copyOf(blockers),
                request.getPerson().getIdentityStatus(), request.getStatus() == Status.SUBMITTED ? sameData(request) : List.of());
    }
    /** Why the permit of an approved request cannot be issued now, apart from a payment that is not recorded yet. */
    private List<String> issueBlockers(PermitRequest request, PermitCharges.Settlement settlement) {
        var blockers = new ArrayList<String>();
        if (settlement != null && settlement.refunds().stream().anyMatch(refund -> refund.status() != Refund.Status.REJECTED)) blockers.add(REFUNDING);
        if (request.getStatus() == Status.EXPIRED) {
            var paidOn = settlement == null ? null : paidOn(settlement);
            if (paidOn == null) blockers.add("Rok za uplatu je istekao. Dozvola se može izdati samo ako je uplata primljena do " + settlement.dueDate().format(DAY));
            else if (paidOn.isAfter(settlement.dueDate())) blockers.add(LATE);
        }
        blockers.addAll(conditions.blockers(request, Phase.ISSUE));
        return blockers;
    }
    private static LocalDate paidOn(PermitCharges.Settlement settlement) {
        return settlement.payments().stream().filter(payment -> payment.reversedAt() == null).map(PermitCharges.PaymentView::collectedOn)
                .findFirst().orElse(null);
    }
    private List<PersonView> sameData(PermitRequest request) {
        var person = request.getPerson();
        return em.createQuery("select p from PersonRegistration g join g.person p where g.organization = :organization and p <> :person"
                        + " and p.normalizedName = :name and p.birthDate = :birthDate order by g.registeredAt, p.id", Person.class)
                .setParameter("organization", request.getOrganization()).setParameter("person", person)
                .setParameter("name", person.getNormalizedName()).setParameter("birthDate", person.getBirthDate())
                .setMaxResults(10).getResultList().stream().map(PermitRequests::person).toList();
    }
    private static PermitView permit(Permit p) {
        return new PermitView(p.getId(), p.getNumber(), p.getHolderFirstName() + " " + p.getHolderLastName(), p.getStartsAt(), p.getEndsAt(),
                p.getIssuedAt(), name(p.getIssuedBy()), p.getRevokedAt(), name(p.getRevokedBy()), p.getRevocationReason());
    }
    private static PersonView person(Person person) {
        return new PersonView(person.getId(), person.getFirstName(), person.getLastName(), person.getBirthDate());
    }
    private static String name(RoleAssignment assignment) { return assignment == null ? null : assignment.getUser().getDisplayName(); }
    void version(Long expected, Long actual) {
        if (expected == null || !expected.equals(actual)) throw new OptimisticLockException("Podaci su promijenjeni. Osvježite pregled.");
    }
    private Instant now() { return conditions.now(); }
}
