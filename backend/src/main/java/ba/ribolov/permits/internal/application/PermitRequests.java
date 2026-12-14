package ba.ribolov.permits.internal.application;

import ba.ribolov.access.api.OperationalAccess;
import ba.ribolov.access.api.Role;
import ba.ribolov.access.model.RoleAssignment;
import ba.ribolov.billing.api.MembershipStanding;
import ba.ribolov.billing.api.PermitCharges;
import ba.ribolov.billing.model.Obligation;
import ba.ribolov.billing.model.Refund;
import ba.ribolov.people.model.IdentityStatus;
import ba.ribolov.people.model.Person;
import ba.ribolov.permits.internal.domain.Permit;
import ba.ribolov.permits.internal.domain.PermitProduct;
import ba.ribolov.permits.internal.domain.PermitRequest;
import ba.ribolov.permits.internal.domain.PermitRequest.StartMode;
import ba.ribolov.permits.internal.domain.PermitRequest.Status;
import ba.ribolov.permits.internal.domain.ProductVersion;
import ba.ribolov.permits.internal.domain.ProductVersion.Duration;
import ba.ribolov.permits.internal.domain.ProductVersion.Purpose;
import ba.ribolov.permits.internal.domain.RequestedPeriod;
import ba.ribolov.rules.api.FishingBans;
import ba.ribolov.waters.model.AreaJurisdiction;
import ba.ribolov.waters.model.FishingArea;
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
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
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
    private static final DateTimeFormatter MOMENT = DateTimeFormatter.ofPattern("dd.MM.yyyy. 'u' HH:mm").withZone(BUSINESS_ZONE);
    /** DOZ-06: a payment for a later start is due within 48 hours of approval, and before the permit starts. */
    private static final java.time.Duration PAYMENT_WINDOW = java.time.Duration.ofHours(48);
    private static final int PAGE = 50;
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
                              Instant paymentDueAt, String permitNumber, boolean permitRevoked, Refund.Status refund, Instant submittedAt) {}
    /**
     * {@code blockers} say why a submitted request cannot be approved, or an approved one issued, right now; they are
     * checked again on the action itself. {@code permit} is the latest permit of the request; {@code earlierPermits} are
     * those it replaced, the latest first (DOZ-12).
     */
    public record Details(RequestView request, String submittedBy, String approvedBy, Instant approvedAt, String closedBy, Instant closedAt,
                          String closeReason, String exemptionBasis, String terms, PermitCharges.Settlement settlement, PermitView permit,
                          List<PermitView> earlierPermits, List<String> blockers) {}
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

    private enum Phase { ENTRY, APPROVAL, ISSUE }
    private record Draft(Person person, ProductVersion version, RequestedPeriod period) {}

    private final EntityManager em;
    private final OperationalAccess access;
    private final PermitCharges charges;
    private final MembershipStanding standing;
    private final FishingBans bans;
    private final PermitNumbers numbers;
    private final Clock clock;
    public PermitRequests(EntityManager em, OperationalAccess access, PermitCharges charges, MembershipStanding standing, FishingBans bans,
            PermitNumbers numbers, Clock clock) {
        this.em = em; this.access = access; this.charges = charges; this.standing = standing; this.bans = bans; this.numbers = numbers;
        this.clock = clock;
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
        refuse(blockers(request, Phase.APPROVAL));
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
        if (request.getStatus() == Status.APPROVED) charges.close(context, request.getObligation(), close.reason());
        request.cancel(context, close.reason(), now());
        em.flush();
        return details(request);
    }

    /** Records the full payment of an approved request; repeating the operation key returns the payment already recorded. */
    public Recorded pay(OperationalAccess.Caller caller, UUID contextId, UUID id, UUID operationKey, PermitCharges.RecordPayment payment) {
        var context = access.require(caller, contextId, STAFF);
        var request = own(context, id, true);
        if (request.getStatus() != Status.APPROVED && request.getStatus() != Status.ISSUED)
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
        if (request.getStatus() != Status.APPROVED) throw new IllegalStateException("Dozvola se izdaje za odobren zahtjev. Osvježite pregled.");
        // Locked after the request, so that a payment or a cancellation in progress is decided first.
        var state = charges.lock(request.getObligation());
        if (state != Obligation.State.SETTLED && state != Obligation.State.EXEMPTED)
            throw new IllegalStateException("Dozvola se izdaje kada je uplata evidentirana.");
        if (charges.refunding(request.getObligation())) throw new IllegalStateException(REFUNDING);
        refuse(blockers(request, Phase.ISSUE));
        var now = now();
        em.persist(new Permit(request, numbers.next(now), context, now));
        em.flush();
    }

    /** The person, the product version offered on the first day and the period, after the checks made on entry. */
    private Draft draft(RoleAssignment context, Submit request) {
        if (request == null) throw new IllegalArgumentException("Unesite podatke o zahtjevu.");
        if (request.personId() == null) throw new IllegalArgumentException("Izaberite osobu.");
        if (request.productId() == null) throw new IllegalArgumentException("Izaberite dozvolu.");
        // A person the association does not keep, or a product of another association, is reported like a missing one.
        var person = em.createQuery("select r.person from PersonRegistration r where r.person.id = :id and r.organization = :organization",
                        Person.class).setParameter("id", request.personId()).setParameter("organization", context.getOrganization())
                .getResultStream().findFirst().orElseThrow(() -> new EntityNotFoundException("Osoba nije dostupna."));
        var product = em.createQuery("select p from PermitProduct p where p.id = :id and p.organization = :organization", PermitProduct.class)
                .setParameter("id", request.productId()).setParameter("organization", context.getOrganization())
                .getResultStream().findFirst().orElseThrow(() -> new EntityNotFoundException("Dozvola nije dostupna."));
        if (product.isRetired()) throw new IllegalStateException("Dozvola je povučena iz prodaje.");
        if (request.firstDay() == null) throw new IllegalArgumentException("Unesite prvi dan dozvole.");
        if (request.firstDay().isBefore(today()))
            throw new IllegalArgumentException("Dozvola ne može važiti unazad. Prvi dan može biti najranije današnji.");
        var version = offeredOn(product, request.firstDay());
        var period = RequestedPeriod.of(version, request.firstDay(), request.lastDay(), today());
        if (version.getValidUntil() != null && period.endDay().isAfter(version.getValidUntil()))
            throw new IllegalStateException("Ponuda ove dozvole traje do " + version.getValidUntil().minusDays(1).format(DAY)
                    + ", pa dozvola ne može važiti duže.");
        var draft = new Draft(person, version, period);
        refuse(blockers(draft, Phase.ENTRY));
        return draft;
    }

    /** The published version offered on the day: the latest one that starts by then, unless its own offer has ended. */
    private ProductVersion offeredOn(PermitProduct product, LocalDate day) {
        var offered = em.createQuery("select v from ProductVersion v where v.product = :product and v.publishedAt is not null"
                        + " and v.validFrom <= :day order by v.validFrom desc, v.id", ProductVersion.class)
                .setParameter("product", product).setParameter("day", day).setMaxResults(1).getResultStream().findFirst()
                .filter(version -> version.getValidUntil() == null || day.isBefore(version.getValidUntil()));
        return offered.orElseThrow(() -> new IllegalStateException("Ova dozvola nije u ponudi za " + day.format(DAY)));
    }

    private List<String> blockers(PermitRequest request, Phase phase) {
        var period = new RequestedPeriod(request.getStartMode(), request.getFirstDay(), request.endDay());
        return blockers(new Draft(request.getPerson(), request.getProductVersion(), period), phase);
    }

    /** Every reason why the request cannot go on now; empty when it can. */
    private List<String> blockers(Draft draft, Phase phase) {
        var result = new ArrayList<String>();
        var version = draft.version();
        var period = draft.period();
        var person = draft.person();
        var organization = version.getProduct().getOrganization();
        var now = now();
        Instant end = PermitRequest.midnight(period.endDay());
        Instant planned = PermitRequest.midnight(period.firstDay());
        // A permit starting today starts when it is issued; until then the check covers the rest of its period from now.
        Instant start = period.startMode() == StartMode.AT_ISSUE && now.isAfter(planned) ? now : planned;
        if (phase != Phase.ISSUE && version.getProduct().isRetired()) result.add("Dozvola je povučena iz prodaje.");
        if (period.startMode() == StartMode.ON_DATE && planned.isBefore(now))
            result.add("Prvi dan dozvole je prošao. Potreban je novi zahtjev s kasnijim početkom.");
        else if (!end.isAfter(now)) result.add("Period dozvole je istekao. Potreban je novi zahtjev.");
        if (phase != Phase.ENTRY && person.getIdentityStatus() != IdentityStatus.VERIFIED)
            result.add("Identitet osobe nije provjeren. Provjerite ga u evidenciji osoba.");
        if (start.isBefore(end)) {
            for (var area : uncovered(organization, version.getAreas(), start, end))
                result.add("Udruženje nema nadležnost nad područjem „" + area.getName() + "” za cijeli period dozvole.");
            for (var ban : bans.blocking(version.getAreas(), start, end))
                result.add("Ribolov je zabranjen na području „" + ban.areaName() + "” od " + MOMENT.format(ban.from())
                        + (ban.until() == null ? " do daljnjeg" : " do " + MOMENT.format(ban.until())) + ". Razlog: " + ban.reason());
        }
        if (version.isMembershipRequired() && !standing.activeThroughout(person, organization, period.firstDay(), period.endDay()))
            result.add("Dozvola traži aktivno članstvo u udruženju za cijeli period (" + period.label() + "). Osoba nema odobreno članstvo"
                    + " s plaćenom članarinom ili oslobođenjem za taj period.");
        // DOZ-09: one permit of a product for a person at a time; a revoked permit no longer counts.
        var existing = em.createQuery("select p from Permit p where p.person = :person and p.product = :product and p.startsAt < :end"
                        + " and p.endsAt > :start and p.revokedAt is null order by p.startsAt", Permit.class)
                .setParameter("person", person).setParameter("product", version.getProduct()).setParameter("start", start)
                .setParameter("end", end).setMaxResults(1).getResultStream().findFirst();
        existing.ifPresent(permit -> result.add("Osoba već ima dozvolu " + permit.getNumber() + " ove vrste od " + MOMENT.format(permit.getStartsAt())
                + " do " + MOMENT.format(permit.getEndsAt()) + "."));
        if (phase == Phase.ENTRY) {
            long open = em.createQuery("select count(r) from PermitRequest r where r.person = :person and r.productVersion.product = :product"
                            + " and r.status in :open and r.firstDay < :endDay and r.endsAt > :start", Long.class)
                    .setParameter("person", person).setParameter("product", version.getProduct())
                    .setParameter("open", List.of(Status.SUBMITTED, Status.APPROVED)).setParameter("endDay", period.endDay())
                    .setParameter("start", planned).getSingleResult();
            if (open > 0) result.add("Za osobu već postoji otvoren zahtjev za ovu dozvolu u tom periodu.");
        }
        return result;
    }

    /** Areas of the coverage that the issuer does not manage without a gap from the start to the end. */
    private List<FishingArea> uncovered(ba.ribolov.organizations.model.Organization organization, Collection<FishingArea> areas, Instant start, Instant end) {
        var jurisdictions = em.createQuery("select j from AreaJurisdiction j where j.organization = :organization and j.area in :areas"
                + " order by j.validFrom, j.id", AreaJurisdiction.class).setParameter("organization", organization).setParameter("areas", areas).getResultList();
        var result = new ArrayList<FishingArea>();
        for (var area : areas.stream().sorted(Comparator.comparing(FishingArea::getName)).toList()) {
            Instant covered = start;
            for (var jurisdiction : jurisdictions) {
                if (!jurisdiction.getArea().getId().equals(area.getId())) continue;
                if (jurisdiction.getValidFrom().isAfter(covered)) break;
                if (jurisdiction.getValidUntil() == null) { covered = null; break; }
                if (jurisdiction.getValidUntil().isAfter(covered)) covered = jurisdiction.getValidUntil();
            }
            if (covered != null && covered.isBefore(end)) result.add(area);
        }
        return result;
    }

    private static void refuse(List<String> blockers) {
        if (!blockers.isEmpty()) throw new IllegalStateException(blockers.get(0));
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
                permit != null && permit.getRevokedAt() != null, refund, request.getSubmittedAt());
    }
    Details details(PermitRequest request) {
        var settlement = request.getObligation() == null ? null : charges.settlement(request.getObligation());
        // Every permit of the request, the latest first: the one issued last and those it replaced.
        var permits = em.createQuery("select p from Permit p join fetch p.issuedBy i join fetch i.user left join fetch p.revokedBy r"
                        + " left join fetch r.user where p.request = :request order by p.issuedAt desc, p.id", Permit.class)
                .setParameter("request", request).getResultList();
        var blockers = new ArrayList<String>();
        if (request.getStatus() == Status.SUBMITTED) blockers.addAll(blockers(request, Phase.APPROVAL));
        if (request.getStatus() == Status.APPROVED) {
            if (settlement != null && settlement.refunds().stream().anyMatch(refund -> refund.status() != Refund.Status.REJECTED)) blockers.add(REFUNDING);
            blockers.addAll(blockers(request, Phase.ISSUE));
        }
        var version = request.getProductVersion();
        var refund = settlement == null || settlement.refunds().isEmpty() ? null : settlement.refunds().get(settlement.refunds().size() - 1).status();
        var view = view(request, settlement == null ? null : settlement.state(), permits.isEmpty() ? null : permits.get(0), refund);
        var shown = permits.stream().map(PermitRequests::permit).toList();
        return new Details(view, name(request.getSubmittedBy()), name(request.getApprovedBy()), request.getApprovedAt(), name(request.getClosedBy()),
                request.getClosedAt(), request.getCloseReason(), version.getExemptionBasis(), version.getTerms(), settlement,
                shown.isEmpty() ? null : shown.get(0), shown.isEmpty() ? List.of() : shown.subList(1, shown.size()), List.copyOf(blockers));
    }
    private static PermitView permit(Permit p) {
        return new PermitView(p.getId(), p.getNumber(), p.getHolderFirstName() + " " + p.getHolderLastName(), p.getStartsAt(), p.getEndsAt(),
                p.getIssuedAt(), name(p.getIssuedBy()), p.getRevokedAt(), name(p.getRevokedBy()), p.getRevocationReason());
    }
    private static PersonView person(Person person) {
        return new PersonView(person.getId(), person.getFirstName(), person.getLastName(), person.getBirthDate());
    }
    private static ProductView product(ProductVersion version) {
        return new ProductView(version.getProduct().getId(), version.getId(), version.getName(), version.getPurpose(), version.getDuration(),
                version.isMembershipRequired(), version.getAreas().stream().sorted(Comparator.comparing(FishingArea::getName).thenComparing(FishingArea::getId))
                .map(area -> new AreaView(area.getId(), area.getName())).toList());
    }
    private static String name(RoleAssignment assignment) { return assignment == null ? null : assignment.getUser().getDisplayName(); }
    private static String money(BigDecimal amount) { return amount.setScale(2, RoundingMode.UNNECESSARY).toPlainString(); }
    void version(Long expected, Long actual) {
        if (expected == null || !expected.equals(actual)) throw new OptimisticLockException("Podaci su promijenjeni. Osvježite pregled.");
    }
    private LocalDate today() { return LocalDate.ofInstant(clock.instant(), BUSINESS_ZONE); }
    private Instant now() { return clock.instant().truncatedTo(ChronoUnit.MICROS); }
}
