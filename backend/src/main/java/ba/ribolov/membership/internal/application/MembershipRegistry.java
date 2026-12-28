package ba.ribolov.membership.internal.application;

import ba.ribolov.access.api.OperationalAccess;
import ba.ribolov.access.api.Role;
import ba.ribolov.access.model.RoleAssignment;
import ba.ribolov.membership.api.MembershipApproved;
import ba.ribolov.membership.internal.domain.MembershipEvent;
import ba.ribolov.membership.model.AssociationMember;
import ba.ribolov.membership.model.Membership;
import ba.ribolov.membership.model.MembershipCategory;
import ba.ribolov.membership.model.MembershipStatus;
import ba.ribolov.people.model.Person;
import ba.ribolov.people.model.PersonRegistration;
import jakarta.persistence.EntityManager;
import jakarta.persistence.EntityNotFoundException;
import jakarta.persistence.LockModeType;
import jakarta.persistence.OptimisticLockException;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Memberships of the people an association keeps. Staff enter a request and decide on it; only
 * the administrator suspends, restores or terminates an approved membership. Approving a request
 * publishes {@link MembershipApproved} in the same transaction; the membership fee is kept by the
 * billing module, so an approved membership by itself says nothing about payment.
 */
@Service
@Transactional
public class MembershipRegistry {
    /** Whether a period is ahead, running or over is a matter of the business date, not of the server's zone. */
    private static final ZoneId BUSINESS_ZONE = ZoneId.of("Europe/Sarajevo");
    public enum Validity { UPCOMING, CURRENT, EXPIRED }

    public record PersonView(UUID id, String firstName, String lastName, LocalDate birthDate) {}
    public record CategoryRef(UUID id, String name) {}
    /** The period is [startDate, endDate); {@code fee} is the amount of the price list version of the request, in BAM. */
    public record View(UUID id, Long version, PersonView person, CategoryRef category, LocalDate startDate, LocalDate endDate,
                       MembershipStatus status, Validity validity, String fee) {}
    /** {@code previousStatus} is null for the request itself. */
    public record HistoryView(UUID id, Instant occurredAt, MembershipStatus previousStatus, MembershipStatus newStatus,
                              String actor, Role actorRole, String reason) {}
    /** The JMBG and identity card number are given only here, in the record of one membership, never in a list. */
    public record Details(View membership, String note, Instant requestedAt, String requestedBy, List<HistoryView> history,
                          String nationalId, String identityCardNumber, String memberNumber) {}
    public record Page<T>(List<T> items, int page, boolean hasNext) {}
    public record Request(UUID personId, UUID categoryId, LocalDate startDate, LocalDate endDate, String note,
                          String nationalId, String identityCardNumber) {
        public Request(UUID personId, UUID categoryId, LocalDate startDate, LocalDate endDate, String note) {
            this(personId, categoryId, startDate, endDate, note, null, null);
        }
    }
    public record ChangeStatus(Long version, MembershipStatus status, String reason) {}

    private final EntityManager em;
    private final OperationalAccess access;
    private final ApplicationEventPublisher events;
    private final Clock clock;
    public MembershipRegistry(EntityManager em, OperationalAccess access, ApplicationEventPublisher events, Clock clock) {
        this.em = em; this.access = access; this.events = events; this.clock = clock;
    }

    @Transactional(readOnly = true)
    public Page<View> list(OperationalAccess.Caller caller, UUID contextId, String search, MembershipStatus status, UUID personId, int page) {
        return list(caller, contextId, search, status, personId, null, page);
    }

    /** {@code year}, when given, keeps the memberships whose period covers at least one day of that calendar year. */
    @Transactional(readOnly = true)
    public Page<View> list(OperationalAccess.Caller caller, UUID contextId, String search, MembershipStatus status, UUID personId,
            Integer year, int page) {
        var context = access.require(caller, contextId, MembershipCatalog.STAFF);
        if (page < 0 || page > 10000) throw new IllegalArgumentException("Neispravna stranica.");
        // Every word must occur in the person's name, in any order.
        var terms = Arrays.stream(Person.normalize(search).split(" ")).filter(term -> !term.isEmpty()).limit(5).toList();
        var jpql = new StringBuilder("select m from Membership m join fetch m.person p join fetch m.category join fetch m.fee"
                + " where m.organization = :organization");
        if (status != null) jpql.append(" and m.status = :status");
        if (personId != null) jpql.append(" and p.id = :person");
        if (year != null) {
            if (year < 2000 || year > 2100) throw new IllegalArgumentException("Neispravna godina.");
            jpql.append(" and m.startDate < :yearEnd and m.endDate > :yearStart");
        }
        for (int i = 0; i < terms.size(); i++) jpql.append(" and p.normalizedName like :term").append(i);
        var query = em.createQuery(jpql + " order by p.lastName, p.firstName, m.startDate desc, m.id", Membership.class)
                .setParameter("organization", context.getOrganization()).setFirstResult(page * 50).setMaxResults(51);
        if (status != null) query.setParameter("status", status);
        if (personId != null) query.setParameter("person", personId);
        if (year != null) query.setParameter("yearStart", LocalDate.of(year, 1, 1)).setParameter("yearEnd", LocalDate.of(year + 1, 1, 1));
        for (int i = 0; i < terms.size(); i++) query.setParameter("term" + i, "%" + terms.get(i) + "%");
        var memberships = query.getResultList();
        var today = today();
        return new Page<>(memberships.stream().limit(50).map(m -> view(m, today)).toList(), page, memberships.size() > 50);
    }

    @Transactional(readOnly = true)
    public Details get(OperationalAccess.Caller caller, UUID contextId, UUID id) {
        var context = access.require(caller, contextId, MembershipCatalog.STAFF);
        return details(requireOwn(context, id));
    }

    public Details request(OperationalAccess.Caller caller, UUID contextId, Request request) {
        var context = access.require(caller, contextId, MembershipCatalog.STAFF);
        if (request.personId() == null || request.categoryId() == null) throw new IllegalArgumentException("Izaberite osobu i kategoriju.");
        // A person that only another association keeps is reported exactly like a missing one.
        var person = em.createQuery("select g.person from PersonRegistration g where g.person.id = :person and g.organization = :organization", Person.class)
                .setParameter("person", request.personId()).setParameter("organization", context.getOrganization())
                .getResultStream().findFirst().orElseThrow(() -> new EntityNotFoundException("Osoba nije dostupna."));
        var category = em.createQuery("select c from MembershipCategory c where c.id = :id and c.organization = :organization", MembershipCategory.class)
                .setParameter("id", request.categoryId()).setParameter("organization", context.getOrganization())
                .getResultStream().findFirst().orElseThrow(() -> new EntityNotFoundException("Kategorija nije dostupna."));
        var membership = new Membership(person, context, category, request.startDate(), request.endDate(), request.note(),
                request.nationalId(), request.identityCardNumber(), now());
        // Said at once, because such a request could not be approved anyway.
        long taken = em.createQuery("select count(m) from Membership m where m.person = :person and m.organization = :organization"
                        + " and m.status in :statuses and m.startDate < :end and m.endDate > :start", Long.class)
                .setParameter("person", person).setParameter("organization", context.getOrganization())
                .setParameter("statuses", List.of(MembershipStatus.APPROVED, MembershipStatus.SUSPENDED))
                .setParameter("start", membership.getStartDate()).setParameter("end", membership.getEndDate()).getSingleResult();
        if (taken > 0) throw overlap();
        em.persist(membership);
        em.flush();
        em.persist(MembershipEvent.requested(context, membership, now()));
        em.flush();
        return details(membership);
    }

    public Details changeStatus(OperationalAccess.Caller caller, UUID contextId, UUID id, ChangeStatus request) {
        var context = access.require(caller, contextId, MembershipCatalog.STAFF);
        if (id == null) throw new IllegalArgumentException("Članstvo je obavezno.");
        var person = em.createQuery("select m.person from Membership m where m.id = :id and m.organization = :organization", Person.class)
                .setParameter("id", id).setParameter("organization", context.getOrganization())
                .getResultStream().findFirst().orElseThrow(() -> new EntityNotFoundException("Članstvo nije dostupno."));
        // All memberships of the person in this association are locked in one order before any of them
        // is read, so two approvals of overlapping requests are decided one after the other.
        var all = em.createQuery("select m from Membership m where m.person = :person and m.organization = :organization order by m.id", Membership.class)
                .setParameter("person", person).setParameter("organization", context.getOrganization())
                .setLockMode(LockModeType.PESSIMISTIC_WRITE).getResultList();
        var membership = all.stream().filter(candidate -> candidate.getId().equals(id)).findFirst()
                .orElseThrow(() -> new EntityNotFoundException("Članstvo nije dostupno."));
        if (request.version() == null || !request.version().equals(membership.getVersion()))
            throw new OptimisticLockException("Podaci su promijenjeni. Osvježite pregled.");
        var target = request.status();
        if (target == null) throw new IllegalArgumentException("Izaberite novo stanje članstva.");
        // Said before anything else, so a closed record is reported as closed whoever asks and however.
        if (!membership.allows(target)) throw new IllegalStateException("Ova promjena stanja nije moguća. Osvježite pregled članstva.");
        boolean decision = membership.getStatus() == MembershipStatus.REQUESTED;
        if (!decision && context.getRole() != Role.ASSOCIATION_ADMIN)
            throw new AccessDeniedException("Odobreno članstvo mijenja administrator udruženja.");
        // Approving and cancelling a request need no explanation; every other change does.
        boolean reasonOptional = decision && (target == MembershipStatus.APPROVED || target == MembershipStatus.CANCELLED);
        boolean blank = request.reason() == null || request.reason().isBlank();
        if ((blank && !reasonOptional) || (!blank && request.reason().strip().length() > 1000))
            throw new IllegalArgumentException("Unesite razlog, najviše 1000 znakova.");
        if (target == MembershipStatus.APPROVED && all.stream().anyMatch(other -> other != membership
                && other.occupies(membership.getStartDate(), membership.getEndDate()))) throw overlap();
        var changedAt = now();
        var previous = membership.change(target, changedAt);
        em.flush();
        var event = MembershipEvent.statusChanged(context, membership, previous, request.reason(), changedAt);
        em.persist(event);
        em.flush();
        // The fee obligation is written by its own module, in this transaction.
        if (decision && target == MembershipStatus.APPROVED) {
            ensureNumber(membership);
            events.publishEvent(new MembershipApproved(membership.getId(), event.getOccurredAt()));
        }
        return details(membership);
    }

    // changeStatus holds the locks of this person's seasons in this association until commit.
    private void ensureNumber(Membership membership) {
        var registration = em.createQuery("select g from PersonRegistration g where g.person = :person and g.organization = :org",
                        PersonRegistration.class)
                .setParameter("person", membership.getPerson()).setParameter("org", membership.getOrganization()).getSingleResult();
        if (em.createQuery("select a.id from AssociationMember a where a.registration = :registration", UUID.class)
                .setParameter("registration", registration).getResultList().isEmpty()) {
            em.persist(new AssociationMember(registration));
            em.flush();
        }
    }

    private String memberNumber(Membership membership) {
        if (!membership.hasBeenApproved()) return null;
        return em.createQuery("select a from AssociationMember a join a.registration g where g.person = :person and g.organization = :org",
                        AssociationMember.class)
                .setParameter("person", membership.getPerson()).setParameter("org", membership.getOrganization())
                .getResultStream().findFirst().map(AssociationMember::displayNumber).orElse(null);
    }

    /** A membership of another association is reported exactly like a missing one. */
    private Membership requireOwn(RoleAssignment context, UUID id) {
        if (id == null) throw new IllegalArgumentException("Članstvo je obavezno.");
        return em.createQuery("select m from Membership m where m.id = :id and m.organization = :organization", Membership.class)
                .setParameter("id", id).setParameter("organization", context.getOrganization())
                .getResultStream().findFirst().orElseThrow(() -> new EntityNotFoundException("Članstvo nije dostupno."));
    }
    private IllegalStateException overlap() {
        return new IllegalStateException("Osoba u tom periodu već ima odobreno ili suspendovano članstvo u ovom udruženju.");
    }
    private Details details(Membership membership) {
        var loaded = em.createQuery("select m from Membership m join fetch m.person join fetch m.category join fetch m.fee"
                        + " join fetch m.requestedBy a join fetch a.user where m = :membership", Membership.class)
                .setParameter("membership", membership).getSingleResult();
        var history = em.createQuery("select e from MembershipEvent e join fetch e.actor a join fetch a.user"
                        + " where e.membership = :membership order by e.occurredAt, e.id", MembershipEvent.class)
                .setParameter("membership", membership).setMaxResults(200).getResultList();
        return new Details(view(loaded, today()), loaded.getNote(), loaded.getRequestedAt(), loaded.getRequestedBy().getUser().getDisplayName(),
                history.stream().map(e -> new HistoryView(e.getId(), e.getOccurredAt(), e.getPreviousStatus(), e.getNewStatus(),
                        e.getActor().getUser().getDisplayName(), e.getActor().getRole(), e.getReason())).toList(),
                loaded.getNationalId(), loaded.getIdentityCardNumber(), memberNumber(loaded));
    }
    private View view(Membership m, LocalDate today) {
        var person = m.getPerson();
        var validity = today.isBefore(m.getStartDate()) ? Validity.UPCOMING : today.isBefore(m.getEndDate()) ? Validity.CURRENT : Validity.EXPIRED;
        return new View(m.getId(), m.getVersion(), new PersonView(person.getId(), person.getFirstName(), person.getLastName(), person.getBirthDate()),
                new CategoryRef(m.getCategory().getId(), m.getCategory().getName()), m.getStartDate(), m.getEndDate(), m.getStatus(), validity,
                MembershipCatalog.money(m.getFee().getAmount()));
    }
    private LocalDate today() { return LocalDate.ofInstant(clock.instant(), BUSINESS_ZONE); }
    private Instant now() { return clock.instant().truncatedTo(ChronoUnit.MICROS); }
}
