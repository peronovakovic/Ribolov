package ba.ribolov.permits.internal.application;

import static ba.ribolov.permits.internal.application.PermitConditions.money;

import ba.ribolov.access.api.PortalAccounts;
import ba.ribolov.access.model.RoleAssignment;
import ba.ribolov.billing.api.PermitCharges;
import ba.ribolov.billing.model.Obligation;
import ba.ribolov.billing.model.Refund;
import ba.ribolov.people.api.PersonIntroductions;
import ba.ribolov.people.model.IdentityStatus;
import ba.ribolov.people.model.Person;
import ba.ribolov.permits.internal.application.PermitConditions.Draft;
import ba.ribolov.permits.internal.application.PermitConditions.Reader;
import ba.ribolov.permits.internal.application.PermitRequests.ProductView;
import ba.ribolov.permits.internal.domain.PermitProduct;
import ba.ribolov.permits.internal.domain.PermitRequest;
import ba.ribolov.permits.internal.domain.PermitRequest.StartMode;
import ba.ribolov.permits.internal.domain.PermitRequest.Status;
import ba.ribolov.permits.internal.domain.ProductVersion;
import ba.ribolov.permits.model.Permit;
import jakarta.persistence.EntityManager;
import jakarta.persistence.EntityNotFoundException;
import jakarta.persistence.OptimisticLockException;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.stream.Collectors;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * An angler's own permit requests in the portal (DOZ-04): sent to the association that offers the permit, followed until
 * the permit is issued, and withdrawn while nobody decided on them. The first request introduces the person to the
 * association. The angler never sees who in the association worked on the request.
 */
@Service
@Transactional
public class AnglerPermitRequests {
    /** A cap on one person's list; the latest requests are kept. */
    private static final int LIMIT = 100;

    /** Business dates, as staff enter them; the association follows from the product. */
    public record Submit(UUID productId, LocalDate firstDay, LocalDate lastDay, UUID productVersionId) {
        public Submit(UUID productId, LocalDate firstDay, LocalDate lastDay) { this(productId, firstDay, lastDay, null); }
    }
    public record Withdraw(Long version) {}
    public record Quote(UUID organizationId, String organizationName, ProductView product, StartMode startMode, LocalDate firstDay,
                        LocalDate lastDay, Instant endsAt, String amount, String exemptionBasis, String terms, IdentityStatus identityStatus) {}
    /**
     * {@code paymentInstructions} and the contacts of the association are given while the request waits for a payment;
     * the instructions are null when the association has not entered them. {@code closeReason} is what staff wrote to
     * explain a rejection or a cancellation.
     */
    public record OwnRequest(UUID id, Long version, UUID organizationId, String organizationName, ProductView product, Status status,
                             StartMode startMode, LocalDate firstDay, LocalDate lastDay, Instant endsAt, String amount, Obligation.State payment,
                             Instant paymentDueAt, String paymentInstructions, String contactEmail, String contactPhone, String permitNumber,
                             Refund.Status refund, Instant submittedAt, Instant approvedAt, Instant expiredAt, Instant closedAt,
                             String closeReason, String terms, boolean withdrawable) {}
    /** {@code identityStatus} is null while the account has no angler profile. */
    public record Overview(IdentityStatus identityStatus, List<OwnRequest> requests) {}

    private final EntityManager em;
    private final PortalAccounts accounts;
    private final PersonIntroductions introductions;
    private final PermitCharges charges;
    private final PermitConditions conditions;
    AnglerPermitRequests(EntityManager em, PortalAccounts accounts, PersonIntroductions introductions, PermitCharges charges,
            PermitConditions conditions) {
        this.em = em; this.accounts = accounts; this.introductions = introductions; this.charges = charges; this.conditions = conditions;
    }

    @Transactional(readOnly = true)
    public Overview overview(PortalAccounts.Caller caller, UUID contextId) {
        var person = findPerson(accounts.requireAngler(caller, contextId));
        if (person == null) return new Overview(null, List.of());
        return new Overview(person.getIdentityStatus(), views(em.createQuery("select r from PermitRequest r join fetch r.organization"
                        + " join fetch r.productVersion v join fetch v.product where r.person = :person order by r.submittedAt desc, r.id", PermitRequest.class)
                .setParameter("person", person).setMaxResults(LIMIT).getResultList()));
    }

    @Transactional(readOnly = true)
    public OwnRequest get(PortalAccounts.Caller caller, UUID contextId, UUID id) {
        return view(own(requirePerson(accounts.requireAngler(caller, contextId)), id));
    }

    @Transactional(readOnly = true)
    public Quote preview(PortalAccounts.Caller caller, UUID contextId, Submit request) {
        var person = requirePerson(accounts.requireAngler(caller, contextId));
        var draft = draft(person, request);
        var version = draft.version();
        var period = draft.period();
        var association = version.getProduct().getOrganization();
        return new Quote(association.getId(), association.getName(), PermitConditions.product(version), period.startMode(), period.firstDay(),
                period.lastDay(), PermitRequest.midnight(period.endDay()), money(version.getPrice()), version.getExemptionBasis(),
                version.getTerms(), person.getIdentityStatus());
    }

    public OwnRequest create(PortalAccounts.Caller caller, UUID contextId, Submit request) {
        var angler = accounts.requireAngler(caller, contextId);
        var person = requirePerson(angler);
        var draft = draft(person, request);
        if (request.productVersionId() != null && !request.productVersionId().equals(draft.version().getId()))
            throw new IllegalStateException("Ponuda dozvole se promijenila. Ponovo provjerite cijenu i uslove prije slanja.");
        var period = draft.period();
        var now = conditions.now();
        introductions.introduce(angler, person, draft.version().getProduct().getOrganization(), now);
        var sent = PermitRequest.sentBy(angler, person, draft.version(), period.startMode(), period.firstDay(),
                PermitRequest.midnight(period.endDay()), now);
        em.persist(sent);
        em.flush();
        return view(sent);
    }

    /** Not locked: the version of the request decides between the angler and staff who act at the same time. */
    public OwnRequest withdraw(PortalAccounts.Caller caller, UUID contextId, UUID id, Withdraw request) {
        var angler = accounts.requireAngler(caller, contextId);
        var own = own(requirePerson(angler), id);
        if (request == null || request.version() == null || !request.version().equals(own.getVersion()))
            throw new OptimisticLockException("Podaci su promijenjeni. Osvježite pregled.");
        own.withdraw(angler, conditions.now());
        em.flush();
        return view(own);
    }

    private Draft draft(Person person, Submit request) {
        if (request == null || request.productId() == null) throw new IllegalArgumentException("Izaberite dozvolu.");
        var product = em.createQuery("select p from PermitProduct p join fetch p.organization where p.id = :id", PermitProduct.class)
                .setParameter("id", request.productId()).getResultStream().findFirst().filter(found -> found.getOrganization().isActive())
                .orElseThrow(() -> new EntityNotFoundException("Dozvola nije dostupna."));
        return conditions.draft(person, product, request.firstDay(), request.lastDay(), Reader.HOLDER);
    }

    private Person findPerson(RoleAssignment angler) {
        return em.createQuery("select a.person from PersonAccount a where a.user = :user and a.endedAt is null", Person.class)
                .setParameter("user", angler.getUser()).getResultStream().findFirst().orElse(null);
    }
    private Person requirePerson(RoleAssignment angler) {
        var person = findPerson(angler);
        if (person == null) throw new IllegalStateException("Prvo otvorite profil ribolovca.");
        return person;
    }
    /** A request of another person is reported exactly like a missing one. */
    private PermitRequest own(Person person, UUID id) {
        return em.createQuery("select r from PermitRequest r where r.id = :id and r.person = :person", PermitRequest.class)
                .setParameter("id", id).setParameter("person", person)
                .getResultStream().findFirst().orElseThrow(() -> new EntityNotFoundException("Zahtjev nije dostupan."));
    }

    private OwnRequest view(PermitRequest request) { return views(List.of(request)).get(0); }
    private List<OwnRequest> views(List<PermitRequest> requests) {
        if (requests.isEmpty()) return List.of();
        var obligations = requests.stream().map(PermitRequest::getObligation).filter(Objects::nonNull).toList();
        var states = charges.states(obligations);
        var refunds = charges.refunds(obligations);
        Map<UUID, Permit> permits = em.createQuery("select p from Permit p where p.request in :requests", Permit.class)
                .setParameter("requests", requests).getResultList().stream()
                .collect(Collectors.toMap(permit -> permit.getRequest().getId(), permit -> permit,
                        (one, other) -> one.getIssuedAt().isAfter(other.getIssuedAt()) ? one : other));
        em.createQuery("select distinct v from ProductVersion v left join fetch v.areas where v in :versions", ProductVersion.class)
                .setParameter("versions", requests.stream().map(PermitRequest::getProductVersion).distinct().toList()).getResultList();
        return requests.stream().map(request -> {
            var association = request.getOrganization();
            var obligation = request.getObligation() == null ? null : request.getObligation().getId();
            var payment = obligation == null ? null : states.get(obligation);
            var permit = permits.get(request.getId());
            boolean pays = request.getStatus() == Status.APPROVED && payment != Obligation.State.SETTLED;
            return new OwnRequest(request.getId(), request.getVersion(), association.getId(), association.getName(),
                    PermitConditions.product(request.getProductVersion()), request.getStatus(), request.getStartMode(), request.getFirstDay(),
                    request.endDay().minusDays(1), request.getEndsAt(), money(request.getAmount()), payment, request.getPaymentDueAt(),
                    pays ? association.getPaymentInstructions() : null, association.getContactEmail(), association.getContactPhone(),
                    permit == null ? null : permit.getNumber(), obligation == null ? null : refunds.get(obligation), request.getSubmittedAt(),
                    request.getApprovedAt(), request.getExpiredAt(), request.getClosedAt(), request.getCloseReason(),
                    request.getProductVersion().getTerms(),
                    request.getStatus() == Status.SUBMITTED && request.getChannel() == PermitRequest.Channel.PORTAL);
        }).toList();
    }
}
