package ba.ribolov.billing.internal.application;

import ba.ribolov.access.api.PortalAccounts;
import ba.ribolov.billing.model.Obligation;
import ba.ribolov.membership.model.AssociationMember;
import ba.ribolov.membership.model.Membership;
import ba.ribolov.membership.model.MembershipStatus;
import ba.ribolov.people.model.Person;
import jakarta.persistence.EntityManager;
import jakarta.persistence.EntityNotFoundException;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** The member's own seasons and their fees, including a request before it has an obligation. */
@Service
@Transactional(readOnly = true)
public class AnglerMemberships {
    private static final ZoneId BUSINESS_ZONE = ZoneId.of("Europe/Sarajevo");
    public enum CardStatus { ACTIVE, INACTIVE, UPCOMING, EXPIRED, SUSPENDED, TERMINATED }
    /** A printable snapshot. The holder comes from the person, not the sign-in account. */
    public record Card(String holder, String organizationName, String memberNumber, String category,
                       LocalDate startDate, LocalDate endDate, CardStatus status, Instant generatedAt) {}
    public record Item(UUID id, Long version, UUID organizationId, String organizationName, String category,
                       LocalDate startDate, LocalDate endDate, MembershipStatus status, boolean active, String amount,
                       Obligation.State payment, LocalDate dueDate, LocalDate paidOn, String contactEmail, String contactPhone,
                       boolean canVisit, boolean withdrawable, String memberNumber) {}
    public record Overview(boolean hasProfile, LocalDate today, List<Item> memberships) {}

    private final EntityManager em;
    private final PortalAccounts accounts;
    private final Clock clock;

    AnglerMemberships(EntityManager em, PortalAccounts accounts, Clock clock) {
        this.em = em;
        this.accounts = accounts;
        this.clock = clock;
    }

    public Overview overview(PortalAccounts.Caller caller, UUID context) {
        var angler = accounts.requireAngler(caller, context);
        var today = LocalDate.now(clock.withZone(BUSINESS_ZONE));
        var person = em.createQuery("select a.person from PersonAccount a where a.user = :user and a.endedAt is null", Person.class)
                .setParameter("user", angler.getUser()).getResultStream().findFirst();
        if (person.isEmpty()) return new Overview(false, today, List.of());

        var rows = em.createQuery("""
                select m, o, p.collectedOn, a from Membership m
                join fetch m.organization join fetch m.category join fetch m.fee
                left join PersonRegistration g on g.person = m.person and g.organization = m.organization
                left join AssociationMember a on a.registration = g
                left join Obligation o on o.membership = m and o.person = m.person and o.organization = m.organization
                left join Payment p on p.obligation = o and p.reversedAt is null
                where m.person = :person order by m.startDate desc, m.requestedAt desc, m.id
                """, Object[].class).setParameter("person", person.get()).getResultList();
        return new Overview(true, today, rows.stream().map(row -> {
            var m = (Membership) row[0];
            var org = m.getOrganization();
            var fee = (Obligation) row[1];
            var paidOn = (LocalDate) row[2];
            var state = fee == null ? null : fee.state(paidOn != null);
            boolean due = state == Obligation.State.UNSETTLED;
            return new Item(m.getId(), m.getVersion(), org.getId(), org.getName(), m.getCategory().getName(),
                    m.getStartDate(), m.getEndDate(), m.getStatus(), FeeLedger.active(m, state, today),
                    FeeLedger.money(fee == null ? m.getFee().getAmount() : fee.getAmount()), state,
                    due ? fee.getDueDate() : null, paidOn, due ? org.getContactEmail() : null, due ? org.getContactPhone() : null,
                    org.isActive(), m.isFromPortal() && m.getStatus() == MembershipStatus.REQUESTED
                            && angler.getId().equals(m.getRequestedBy().getId()),
                    m.hasBeenApproved() && row[3] instanceof AssociationMember member ? member.displayNumber() : null);
        }).toList());
    }

    public Card card(PortalAccounts.Caller caller, UUID context, UUID id) {
        var angler = accounts.requireAngler(caller, context);
        var row = em.createQuery("""
                select m, a, o, p.collectedOn from Membership m
                join fetch m.person join fetch m.organization join fetch m.category
                join PersonAccount u on u.person = m.person and u.endedAt is null
                join PersonRegistration g on g.person = m.person and g.organization = m.organization
                join AssociationMember a on a.registration = g
                left join Obligation o on o.membership = m and o.person = m.person and o.organization = m.organization
                left join Payment p on p.obligation = o and p.reversedAt is null
                where m.id = :id and u.user = :user
                """, Object[].class).setParameter("id", id).setParameter("user", angler.getUser())
                .getResultStream().findFirst().orElseThrow(EntityNotFoundException::new);
        var membership = (Membership) row[0];
        if (!membership.hasBeenApproved()) throw new EntityNotFoundException();
        var member = (AssociationMember) row[1];
        var fee = (Obligation) row[2];
        var generatedAt = clock.instant();
        var today = LocalDate.ofInstant(generatedAt, BUSINESS_ZONE);
        var person = membership.getPerson();
        return new Card(person.getFirstName() + " " + person.getLastName(), membership.getOrganization().getName(),
                member.displayNumber(), membership.getCategory().getName(), membership.getStartDate(), membership.getEndDate(),
                cardStatus(membership, fee == null ? null : fee.state(row[3] != null), today), generatedAt);
    }

    private static CardStatus cardStatus(Membership membership, Obligation.State state, LocalDate today) {
        if (membership.getStatus() == MembershipStatus.TERMINATED) return CardStatus.TERMINATED;
        if (membership.getStatus() == MembershipStatus.SUSPENDED) return CardStatus.SUSPENDED;
        if (!today.isBefore(membership.getEndDate())) return CardStatus.EXPIRED;
        if (today.isBefore(membership.getStartDate())) return CardStatus.UPCOMING;
        return FeeLedger.active(membership, state, today) ? CardStatus.ACTIVE : CardStatus.INACTIVE;
    }
}
