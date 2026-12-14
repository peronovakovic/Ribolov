package ba.ribolov.billing.internal.application;

import ba.ribolov.billing.api.MembershipStanding;
import ba.ribolov.billing.model.Obligation;
import ba.ribolov.billing.model.Obligation.Outcome;
import ba.ribolov.membership.model.Membership;
import ba.ribolov.membership.model.MembershipStatus;
import ba.ribolov.organizations.model.Organization;
import ba.ribolov.people.model.Person;
import jakarta.persistence.EntityManager;
import java.time.LocalDate;
import java.util.HashSet;
import java.util.Objects;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Service
@Transactional(propagation = Propagation.MANDATORY)
class MembershipStandingCheck implements MembershipStanding {
    private final EntityManager em;
    MembershipStandingCheck(EntityManager em) { this.em = em; }

    @Override
    public boolean activeThroughout(Person person, Organization organization, LocalDate firstDay, LocalDate endDay) {
        Objects.requireNonNull(person); Objects.requireNonNull(organization);
        if (firstDay == null || endDay == null || !endDay.isAfter(firstDay)) throw new IllegalArgumentException("Period nije ispravan.");
        var memberships = em.createQuery("select m from Membership m where m.person = :person and m.organization = :organization"
                        + " and m.status = :approved and m.endDate > :first and m.startDate < :end order by m.startDate, m.id", Membership.class)
                .setParameter("person", person).setParameter("organization", organization).setParameter("approved", MembershipStatus.APPROVED)
                .setParameter("first", firstDay).setParameter("end", endDay).getResultList();
        if (memberships.isEmpty()) return false;
        var obligations = em.createQuery("select o from Obligation o where o.membership in :memberships", Obligation.class)
                .setParameter("memberships", memberships).getResultList();
        if (obligations.isEmpty()) return false;
        var paid = new HashSet<>(em.createQuery("select x.obligation.id from Payment x where x.obligation in :obligations and x.reversedAt is null",
                UUID.class).setParameter("obligations", obligations).getResultList());
        var settled = new HashSet<UUID>();
        for (var obligation : obligations)
            if (obligation.getOutcome() == Outcome.EXEMPTED || (obligation.getOutcome() == null && paid.contains(obligation.getId())))
                settled.add(obligation.getMembership().getId());
        // Walks the active memberships by their start; a gap before the end means the period is not covered.
        LocalDate covered = firstDay;
        for (var membership : memberships) {
            if (!settled.contains(membership.getId())) continue;
            if (membership.getStartDate().isAfter(covered)) break;
            if (membership.getEndDate().isAfter(covered)) covered = membership.getEndDate();
            if (!covered.isBefore(endDay)) return true;
        }
        return false;
    }
}
