package ba.ribolov.membership.internal.application;

import ba.ribolov.access.api.PortalAccounts;
import ba.ribolov.access.model.RoleAssignment;
import ba.ribolov.membership.internal.domain.MembershipEvent;
import ba.ribolov.membership.model.Membership;
import ba.ribolov.membership.model.MembershipCategory;
import ba.ribolov.membership.model.MembershipStatus;
import ba.ribolov.people.api.PersonIntroductions;
import ba.ribolov.people.model.Person;
import jakarta.persistence.EntityManager;
import jakarta.persistence.EntityNotFoundException;
import jakarta.persistence.LockModeType;
import jakarta.persistence.OptimisticLockException;
import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** CLA-01. An angler can request a season and withdraw it before staff decide. */
@Service
@Transactional
public class AnglerMembershipRequests {
    public record Selection(UUID categoryId, int year) {}
    public record Submit(UUID categoryId, int year, UUID feeId, Long feeVersion, String note) {}
    public record Quote(String organizationName, String category, LocalDate startDate, LocalDate endDate,
                        UUID feeId, Long feeVersion, String amount) {}
    public record Withdraw(Long version) {}
    public record Result(UUID id, Long version, MembershipStatus status) {}

    private final EntityManager em;
    private final PortalAccounts accounts;
    private final PersonIntroductions introductions;
    private final Clock clock;

    AnglerMembershipRequests(EntityManager em, PortalAccounts accounts, PersonIntroductions introductions, Clock clock) {
        this.em = em;
        this.accounts = accounts;
        this.introductions = introductions;
        this.clock = clock;
    }

    @Transactional(readOnly = true)
    public Quote preview(PortalAccounts.Caller caller, UUID context, Selection request) {
        var angler = accounts.requireAngler(caller, context);
        var draft = draft(angler, request.categoryId(), request.year(), null);
        var fee = draft.getFee();
        return new Quote(draft.getOrganization().getName(), draft.getCategory().getName(), draft.getStartDate(), draft.getEndDate(),
                fee.getId(), fee.getVersion(), MembershipCatalog.money(fee.getAmount()));
    }

    public Result submit(PortalAccounts.Caller caller, UUID context, Submit request) {
        var angler = accounts.requireAngler(caller, context);
        var membership = draft(angler, request.categoryId(), request.year(), request.note());
        var fee = membership.getFee();
        if (!fee.getId().equals(request.feeId()) || !fee.getVersion().equals(request.feeVersion()))
            throw new IllegalStateException("Članarina se promijenila. Ponovo provjerite iznos prije slanja.");
        em.lock(fee, LockModeType.OPTIMISTIC);
        var now = membership.getRequestedAt();
        introductions.introduce(angler, membership.getPerson(), membership.getOrganization(), now);
        em.persist(membership);
        em.flush();
        em.persist(MembershipEvent.requested(angler, membership, now));
        em.flush();
        return new Result(membership.getId(), membership.getVersion(), membership.getStatus());
    }

    public Result withdraw(PortalAccounts.Caller caller, UUID context, UUID id, Withdraw request) {
        var angler = accounts.requireAngler(caller, context);
        var membership = em.createQuery("select m from Membership m where m.id = :id and m.person = :person"
                        + " and m.fromPortal = true and m.requestedBy = :angler", Membership.class)
                .setParameter("id", id).setParameter("person", person(angler)).setParameter("angler", angler)
                .getResultStream().findFirst().orElseThrow(EntityNotFoundException::new);
        if (!membership.getVersion().equals(request.version())) throw new OptimisticLockException();
        if (membership.getStatus() != MembershipStatus.REQUESTED)
            throw new IllegalStateException("Zahtjev se može povući samo dok čeka odluku.");
        var now = clock.instant().truncatedTo(ChronoUnit.MICROS);
        var previous = membership.change(MembershipStatus.CANCELLED, now);
        em.flush();
        em.persist(MembershipEvent.statusChanged(angler, membership, previous, "Zahtjev je povukao podnosilac.", now));
        em.flush();
        return new Result(membership.getId(), membership.getVersion(), membership.getStatus());
    }

    private Person person(RoleAssignment angler) {
        return em.createQuery("select a.person from PersonAccount a where a.user = :user and a.endedAt is null", Person.class)
                .setParameter("user", angler.getUser()).getResultStream().findFirst()
                .orElseThrow(() -> new IllegalStateException("Prvo otvorite profil ribolovca."));
    }

    private Membership draft(RoleAssignment angler, UUID categoryId, int year, String note) {
        var person = person(angler);
        var now = clock.instant().truncatedTo(ChronoUnit.MICROS);
        int current = LocalDate.ofInstant(now, ZoneId.of("Europe/Sarajevo")).getYear();
        if (year != current && year != current + 1)
            throw new IllegalArgumentException("Izaberite tekuću ili sljedeću godinu.");
        if (categoryId == null) throw new IllegalArgumentException("Izaberite kategoriju.");
        var category = em.createQuery("select distinct c from MembershipCategory c join fetch c.organization"
                        + " left join fetch c.fees where c.id = :id and c.retiredAt is null", MembershipCategory.class)
                .setParameter("id", categoryId).getResultStream().findFirst()
                .filter(c -> c.getOrganization().isActive()).orElseThrow(EntityNotFoundException::new);
        var draft = Membership.requestedByAngler(person, angler, category, year, note, now);
        var conflicts = em.createQuery("select m.id from Membership m where m.person = :person and m.organization = :org"
                        + " and m.status in :statuses and m.startDate < :end and m.endDate > :start", UUID.class)
                .setParameter("person", person).setParameter("org", category.getOrganization())
                .setParameter("statuses", List.of(MembershipStatus.REQUESTED, MembershipStatus.APPROVED, MembershipStatus.SUSPENDED))
                .setParameter("start", draft.getStartDate()).setParameter("end", draft.getEndDate()).setMaxResults(1).getResultList();
        if (!conflicts.isEmpty()) throw new IllegalStateException("Za ovu godinu već imate članstvo ili zahtjev u ovom udruženju. Pogledajte „Moja članstva”.");
        return draft;
    }
}
