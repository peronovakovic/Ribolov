package ba.ribolov.inbox.internal;

import ba.ribolov.access.api.PortalAccounts;
import ba.ribolov.billing.model.Payment;
import ba.ribolov.membership.model.Membership;
import ba.ribolov.membership.model.MembershipStatus;
import ba.ribolov.people.model.PersonAccount;
import ba.ribolov.permits.internal.domain.PermitRequest;
import ba.ribolov.permits.model.Permit;
import ba.ribolov.rules.internal.domain.FishingBan;
import jakarta.persistence.EntityManager;
import jakarta.persistence.EntityNotFoundException;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.util.*;
import org.hibernate.Session;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Events are projected from the angler's own records. Expiry follows server time even without a background job. */
@Service
@Transactional(readOnly = true)
public class AnglerInbox {
    static final int LIMIT = 100;

    public enum Kind {
        REQUEST_APPROVED, REQUEST_REJECTED, REQUEST_EXPIRED, PERMIT_PAID,
        PERMIT_ISSUED, PERMIT_REVOKED, PERMIT_EXPIRED,
        MEMBERSHIP_APPROVED, MEMBERSHIP_REJECTED, MEMBERSHIP_PAID,
        BAN_PUBLISHED, BAN_LIFTED, BAN_WITHDRAWN
    }
    public record Item(UUID id, Kind kind, UUID targetId, String organizationName, String subject, Instant occurredAt, boolean read) {}
    public record Overview(long unread, List<Item> items) {}
    record Event(UUID id, Kind kind, UUID sourceId, UUID targetId, String organization, String subject, Instant at) {
        Item item(boolean read) { return new Item(id, kind, targetId, organization, subject, at, read); }
    }

    private final EntityManager em;
    private final PortalAccounts accounts;
    private final Clock clock;
    private final boolean databaseContext;

    AnglerInbox(EntityManager em, PortalAccounts accounts, Clock clock,
                @Value("${ribolov.database.identity-context:true}") boolean databaseContext) {
        this.em = em;
        this.accounts = accounts;
        this.clock = clock;
        this.databaseContext = databaseContext;
    }

    public Overview overview(PortalAccounts.Caller caller, UUID context) {
        return inbox(caller, context, Set.of());
    }

    /** Acknowledge only the IDs displayed by the client, even when a new event arrives during "read all". */
    @Transactional
    public Overview read(PortalAccounts.Caller caller, UUID context, List<UUID> ids) {
        if (ids == null || ids.isEmpty() || ids.size() > LIMIT || ids.stream().anyMatch(Objects::isNull))
            throw new IllegalArgumentException("Izaberite obavještenja.");
        return inbox(caller, context, Set.copyOf(ids));
    }

    private Overview inbox(PortalAccounts.Caller caller, UUID context, Set<UUID> selected) {
        var angler = accounts.requireAngler(caller, context);
        var link = em.createQuery("select a from PersonAccount a where a.user = :user and a.endedAt is null", PersonAccount.class)
                .setParameter("user", angler.getUser()).getResultStream().findFirst().orElse(null);
        if (link == null && selected.isEmpty()) return new Overview(0, List.of());
        if (link == null) throw new EntityNotFoundException();

        // Serialize double clicks and concurrent acknowledgements from two devices on this link.
        if (!selected.isEmpty() && databaseContext)
            em.createNativeQuery("select pg_advisory_xact_lock(hashtextextended(:key, 0))")
                    .setParameter("key", "inbox:" + link.getId()).getSingleResult();
        var now = clock.instant();
        var feed = new Feed(link, now);
        memberships(feed);
        requests(feed);
        permits(feed);
        favoriteBans(feed);
        var events = feed.events.stream().sorted(Comparator.comparing(Event::at).reversed().thenComparing(Event::id))
                .limit(LIMIT).toList();
        var ids = events.stream().map(Event::id).toList();
        if (!ids.containsAll(selected)) throw new EntityNotFoundException();
        if (ids.isEmpty()) return new Overview(0, List.of());

        var seen = new HashSet<>(em.createQuery("select r.id from NotificationRead r where r.account = :link and r.id in :ids", UUID.class)
                .setParameter("link", link).setParameter("ids", ids).getResultList());
        for (var event : events) {
            if (selected.contains(event.id()) && seen.add(event.id())) em.persist(receipt(link, event, now));
        }
        return new Overview(events.size() - seen.size(), events.stream().map(e -> e.item(seen.contains(e.id()))).toList());
    }

    private NotificationRead receipt(PersonAccount link, Event event, Instant now) {
        var receipt = new NotificationRead(link, event.id(), event.kind(), now);
        switch (event.kind()) {
            case MEMBERSHIP_APPROVED, MEMBERSHIP_REJECTED -> receipt.membership = em.getReference(Membership.class, event.sourceId());
            case REQUEST_APPROVED, REQUEST_REJECTED, REQUEST_EXPIRED -> receipt.request = em.getReference(PermitRequest.class, event.sourceId());
            case PERMIT_ISSUED, PERMIT_EXPIRED, PERMIT_REVOKED -> receipt.permit = em.getReference(Permit.class, event.sourceId());
            case MEMBERSHIP_PAID, PERMIT_PAID -> receipt.payment = em.getReference(Payment.class, event.sourceId());
            case BAN_PUBLISHED, BAN_LIFTED, BAN_WITHDRAWN -> receipt.ban = em.getReference(FishingBan.class, event.sourceId());
        }
        return receipt;
    }

    private static final class Feed {
        final PersonAccount link;
        final Instant now;
        final List<Event> events = new ArrayList<>();

        Feed(PersonAccount link, Instant now) { this.link = link; this.now = now; }

        void add(Kind kind, UUID source, UUID target, String org, String subject, Instant at) {
            if (at == null || at.isBefore(link.getLinkedAt()) || at.isAfter(now)) return;
            // A new link starts a separate inbox. A new payment after a reversal is a distinct event.
            var id = UUID.nameUUIDFromBytes((link.getId() + ":" + kind + ":" + source).getBytes(StandardCharsets.UTF_8));
            events.add(new Event(id, kind, source, target, org, subject, at));
        }
    }

    private void favoriteBans(Feed feed) {
        // Use the limited projection even for a lifted ban, whose administrative details stay private.
        var changes = em.unwrap(Session.class).createNativeQuery("""
                select ban_id, area_id, organization_name, title, kind, occurred_at
                from notifications.favorite_ban_event
                where account_id = :account and occurred_at <= :now
                order by occurred_at desc, ban_id, kind
                """, Object[].class)
                .addScalar("ban_id", UUID.class).addScalar("area_id", UUID.class)
                .addScalar("organization_name", String.class).addScalar("title", String.class)
                .addScalar("kind", String.class).addScalar("occurred_at", Instant.class)
                .setParameter("account", feed.link.getId()).setParameter("now", feed.now)
                .setMaxResults(LIMIT).getResultList();
        for (var change : changes) {
            feed.add(Kind.valueOf((String) change[4]), (UUID) change[0], (UUID) change[1],
                    (String) change[2], (String) change[3], (Instant) change[5]);
        }
    }

    private record Season(UUID id, String org, String category, LocalDate start, MembershipStatus status,
                          Instant decided, UUID payment, Instant paid) {}
    private void memberships(Feed feed) {
        var rows = em.createQuery("""
                select m.id, m.organization.name, m.category.name, m.startDate, m.status, m.decidedAt, p.id, p.recordedAt
                from Membership m
                left join Obligation o on o.membership = m and o.person = m.person
                left join Payment p on p.obligation = o and p.reversedAt is null
                where m.person = :person and (m.decidedAt is not null or p.id is not null)
                order by coalesce(p.recordedAt, m.decidedAt) desc, m.id
                """, Season.class).setParameter("person", feed.link.getPerson()).setMaxResults(LIMIT).getResultList();
        for (var m : rows) {
            String subject = m.category + " · " + m.start.getYear();
            var decision = m.status == MembershipStatus.REJECTED ? Kind.MEMBERSHIP_REJECTED : Kind.MEMBERSHIP_APPROVED;
            feed.add(decision, m.id, m.id, m.org, subject, m.decided);
            feed.add(Kind.MEMBERSHIP_PAID, m.payment, m.id, m.org, subject, m.paid);
        }
    }

    private record Request(UUID id, String org, String product, Instant approved, Instant rejected, Instant expired,
                           UUID payment, Instant paid) {}
    private void requests(Feed feed) {
        var rows = em.createQuery("""
                select r.id, r.organization.name, r.productVersion.name, r.approvedAt, r.closedAt, r.expiredAt, p.id, p.recordedAt
                from PermitRequest r left join Payment p on p.obligation = r.obligation and p.reversedAt is null
                where r.person = :person and (r.approvedAt is not null or r.status = REJECTED)
                order by coalesce(p.recordedAt, r.expiredAt, r.approvedAt, r.closedAt) desc, r.id
                """, Request.class).setParameter("person", feed.link.getPerson()).setMaxResults(LIMIT).getResultList();
        for (var r : rows) {
            if (r.approved == null) feed.add(Kind.REQUEST_REJECTED, r.id, r.id, r.org, r.product, r.rejected);
            else feed.add(Kind.REQUEST_APPROVED, r.id, r.id, r.org, r.product, r.approved);
            feed.add(Kind.REQUEST_EXPIRED, r.id, r.id, r.org, r.product, r.expired);
            feed.add(Kind.PERMIT_PAID, r.payment, r.id, r.org, r.product, r.paid);
        }
    }

    private record Document(UUID id, String org, String product, String number, Instant issued, Instant revoked, Instant ends) {}
    private void permits(Feed feed) {
        // Keep the same documents as "Moje dozvole" so even an archived target is reachable.
        var rows = em.createQuery("""
                select p.id, p.organization.name, p.productVersion.name, p.number, p.issuedAt, p.revokedAt, p.endsAt
                from Permit p where p.person = :person order by p.issuedAt desc, p.id
                """, Document.class).setParameter("person", feed.link.getPerson()).setMaxResults(LIMIT).getResultList();
        for (var p : rows) {
            String subject = p.product + " · " + p.number;
            feed.add(Kind.PERMIT_ISSUED, p.id, p.id, p.org, subject, p.issued);
            if (p.revoked != null) feed.add(Kind.PERMIT_REVOKED, p.id, p.id, p.org, subject, p.revoked);
            else feed.add(Kind.PERMIT_EXPIRED, p.id, p.id, p.org, subject, p.ends);
        }
    }
}
