package ba.ribolov.people.internal.application;

import ba.ribolov.access.api.OperationalAccess;
import ba.ribolov.access.api.Role;
import ba.ribolov.access.model.RoleAssignment;
import ba.ribolov.people.internal.domain.AccountInvitation;
import ba.ribolov.people.internal.domain.PersonEvent;
import ba.ribolov.people.model.*;
import jakarta.persistence.EntityManager;
import jakarta.persistence.EntityNotFoundException;
import jakarta.persistence.OptimisticLockException;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.Arrays;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * The administrator and operators of an association keep the people their association recorded.
 * Nobody searches people of other associations, and the system level has no access at all.
 */
@Service
@Transactional
public class PersonRegistry {
    static final Set<Role> STAFF = Set.of(Role.ASSOCIATION_ADMIN, Role.OPERATOR);
    /** Calendar rules such as the age limit use the business time zone, not the server's. */
    private static final ZoneId BUSINESS_ZONE = ZoneId.of("Europe/Sarajevo");

    public record View(UUID id, Long version, String firstName, String lastName, LocalDate birthDate,
                       String residenceCountry, String email, String phone, IdentityStatus identityStatus) {}
    public record VerificationView(UUID id, VerificationMethod method, Instant verifiedAt, String verifiedBy, String note) {}
    /** The current link to a portal account; the account's own data is never shown to staff. */
    public record AccountView(UUID id, Long version, Instant linkedAt) {}
    public record InvitationView(UUID id, Long version, String email, Instant createdAt, Instant expiresAt, String status,
                                 Instant sentAt, int attempts, String deliveryFailure) {}
    /** {@code invitation} is the latest account invitation of this association for the person, in any state. */
    public record Details(View person, Instant registeredAt, String registeredBy, List<VerificationView> verifications,
                          AccountView account, InvitationView invitation) {}
    public record Page<T>(List<T> items, int page, boolean hasNext) {}
    /** {@code confirmedDistinct} is optional; only an explicit true saves a person despite duplicate candidates. */
    public record Register(String firstName, String lastName, LocalDate birthDate, String residenceCountry,
                           String email, String phone, Boolean confirmedDistinct) {}
    public record Update(Long version, String firstName, String lastName, LocalDate birthDate, String residenceCountry,
                         String email, String phone, String reason) {}
    public record Verify(Long version, VerificationMethod method, String note) {}
    public record EventView(UUID id, Instant occurredAt, String action, String actor, Role actorRole, String reason,
                            String previousFirstName, String previousLastName, LocalDate previousBirthDate) {}

    private final EntityManager em;
    private final OperationalAccess access;
    private final Clock clock;
    public PersonRegistry(EntityManager em, OperationalAccess access, Clock clock) {
        this.em = em; this.access = access; this.clock = clock;
    }

    @Transactional(readOnly = true)
    public Page<View> list(OperationalAccess.Caller caller, UUID contextId, String search, int page) {
        var context = access.require(caller, contextId, STAFF);
        if (page < 0 || page > 10000) throw new IllegalArgumentException("Neispravna stranica.");
        // Every word must occur in the name, in any order: "saric marko" finds "Marko Šarić".
        var terms = Arrays.stream(Person.normalize(search).split(" ")).filter(term -> !term.isEmpty()).limit(5).toList();
        var jpql = new StringBuilder("select p from Person p where exists (select g.id from PersonRegistration g"
                + " where g.person = p and g.organization = :organization)");
        for (int i = 0; i < terms.size(); i++) jpql.append(" and p.normalizedName like :term").append(i);
        var query = em.createQuery(jpql + " order by p.lastName, p.firstName, p.id", Person.class)
                .setParameter("organization", context.getOrganization()).setFirstResult(page * 50).setMaxResults(51);
        for (int i = 0; i < terms.size(); i++) query.setParameter("term" + i, "%" + terms.get(i) + "%");
        var people = query.getResultList();
        return new Page<>(people.stream().limit(50).map(this::view).toList(), page, people.size() > 50);
    }

    @Transactional(readOnly = true)
    public Details get(OperationalAccess.Caller caller, UUID contextId, UUID id) {
        var context = access.require(caller, contextId, STAFF);
        return details(requireOwn(context, id));
    }

    public Details register(OperationalAccess.Caller caller, UUID contextId, Register request) {
        var context = access.require(caller, contextId, STAFF);
        var person = new Person(request.firstName(), request.lastName(), request.birthDate(), request.residenceCountry(),
                request.email(), request.phone(), today());
        if (!Boolean.TRUE.equals(request.confirmedDistinct())) {
            // A match is a hint, not proof of the same individual; the operator decides and nothing is merged.
            var candidates = em.createQuery("select p from Person p where p.normalizedName = :name and p.birthDate = :birthDate"
                            + " and exists (select g.id from PersonRegistration g where g.person = p and g.organization = :organization)"
                            + " order by p.lastName, p.firstName, p.id", Person.class)
                    .setParameter("name", person.getNormalizedName()).setParameter("birthDate", person.getBirthDate())
                    .setParameter("organization", context.getOrganization()).setMaxResults(10).getResultList();
            if (!candidates.isEmpty()) throw new DuplicateCandidates(candidates.stream().map(this::view).toList());
        }
        var registration = new PersonRegistration(person, context, now());
        em.persist(person);
        em.persist(registration);
        em.flush();
        em.persist(PersonEvent.registered(context, person, now()));
        em.flush();
        return details(registration);
    }

    public Details update(OperationalAccess.Caller caller, UUID contextId, UUID id, Update request) {
        var context = access.require(caller, contextId, STAFF);
        var registration = requireOwn(context, id);
        var person = registration.getPerson();
        version(person, request.version());
        // Checked before anything is changed, so a rejected request leaves no partial state.
        if (request.reason() == null || request.reason().isBlank() || request.reason().strip().length() > 1000)
            throw new IllegalArgumentException("Unesite razlog promjene, najviše 1000 znakova.");
        String firstName = person.getFirstName(), lastName = person.getLastName();
        LocalDate birthDate = person.getBirthDate();
        boolean identityChanged = person.updateIdentity(request.firstName(), request.lastName(), request.birthDate(), today());
        person.updateContact(request.residenceCountry(), request.email(), request.phone());
        em.flush();
        em.persist(identityChanged ? PersonEvent.updated(context, person, request.reason(), firstName, lastName, birthDate, now())
                : PersonEvent.updated(context, person, request.reason(), null, null, null, now()));
        em.flush();
        return details(registration);
    }

    public Details verifyIdentity(OperationalAccess.Caller caller, UUID contextId, UUID id, Verify request) {
        var context = access.require(caller, contextId, STAFF);
        var registration = requireOwn(context, id);
        var person = registration.getPerson();
        version(person, request.version());
        var verification = new IdentityVerification(person, context, request.method(), request.note(), now());
        em.persist(verification);
        em.flush();
        em.persist(PersonEvent.verified(context, verification, now()));
        em.flush();
        return details(registration);
    }

    /** The business audit of an association is available to its administrator, not to operators. */
    @Transactional(readOnly = true)
    public Page<EventView> events(OperationalAccess.Caller caller, UUID contextId, UUID id, int page) {
        var context = access.require(caller, contextId, STAFF);
        if (context.getRole() != Role.ASSOCIATION_ADMIN) throw new AccessDeniedException("Historiju promjena pregleda administrator udruženja.");
        if (page < 0 || page > 10000) throw new IllegalArgumentException("Neispravna stranica.");
        var person = requireOwn(context, id).getPerson();
        // Outer joins: staff never read the account of a person who connected it themselves.
        var events = em.createQuery("select e, u.displayName, a.role from PersonEvent e left join e.actor a left join a.user u"
                        + " where e.person = :person and e.organization = :organization order by e.occurredAt desc, e.id", Object[].class)
                .setParameter("person", person).setParameter("organization", context.getOrganization())
                .setFirstResult(page * 50).setMaxResults(51).getResultList();
        return new Page<>(events.stream().limit(50).map(row -> {
            var e = (PersonEvent) row[0];
            boolean self = e.getAction() == PersonEvent.Action.ACCOUNT_LINKED || e.getAction() == PersonEvent.Action.SELF_REGISTERED;
            return new EventView(e.getId(), e.getOccurredAt(), e.getAction().name(), self ? null : (String) row[1],
                    self ? Role.ANGLER : (Role) row[2], e.getReason(),
                    e.getPreviousFirstName(), e.getPreviousLastName(), e.getPreviousBirthDate());
        }).toList(), page, events.size() > 50);
    }

    /** A person recorded only by another association is reported exactly like a missing one. */
    PersonRegistration requireOwn(RoleAssignment context, UUID id) {
        if (id == null) throw new IllegalArgumentException("Osoba je obavezna.");
        return em.createQuery("select g from PersonRegistration g join fetch g.person join fetch g.registeredBy a join fetch a.user"
                        + " where g.person.id = :person and g.organization = :organization", PersonRegistration.class)
                .setParameter("person", id).setParameter("organization", context.getOrganization())
                .getResultStream().findFirst().orElseThrow(() -> new EntityNotFoundException("Osoba nije dostupna."));
    }
    void version(Person person, Long expected) {
        if (expected == null || !expected.equals(person.getVersion()))
            throw new OptimisticLockException("Podaci su promijenjeni. Osvježite pregled.");
    }
    Details details(PersonRegistration registration) {
        var person = registration.getPerson();
        var verifications = em.createQuery("select v from IdentityVerification v join fetch v.verifiedBy a join fetch a.user"
                        + " where v.person = :person order by v.verifiedAt desc, v.id", IdentityVerification.class)
                .setParameter("person", person).setMaxResults(100).getResultList();
        var account = em.createQuery("select a from PersonAccount a where a.person = :person and a.endedAt is null", PersonAccount.class)
                .setParameter("person", person).getResultStream().findFirst()
                .map(a -> new AccountView(a.getId(), a.getVersion(), a.getLinkedAt())).orElse(null);
        var now = now();
        var invitation = em.createQuery("select i from AccountInvitation i where i.person = :person and i.organization = :organization"
                        + " order by i.createdAt desc, i.id", AccountInvitation.class)
                .setParameter("person", person).setParameter("organization", registration.getOrganization()).setMaxResults(1)
                .getResultStream().findFirst().map(i -> new InvitationView(i.getId(), i.getVersion(), i.getEmail(), i.getCreatedAt(),
                        i.getExpiresAt(), i.status(now), i.getSentAt(), i.getAttempts(), i.getDeliveryFailure())).orElse(null);
        return new Details(view(person), registration.getRegisteredAt(), registration.getRegisteredBy().getUser().getDisplayName(),
                verifications.stream().map(v -> new VerificationView(v.getId(), v.getMethod(), v.getVerifiedAt(),
                        v.getVerifiedBy().getUser().getDisplayName(), v.getNote())).toList(), account, invitation);
    }
    private View view(Person person) {
        return new View(person.getId(), person.getVersion(), person.getFirstName(), person.getLastName(), person.getBirthDate(),
                person.getResidenceCountry(), person.getEmail(), person.getPhone(), person.getIdentityStatus());
    }
    private LocalDate today() { return LocalDate.ofInstant(clock.instant(), BUSINESS_ZONE); }
    Instant now() { return clock.instant().truncatedTo(ChronoUnit.MICROS); }
}
