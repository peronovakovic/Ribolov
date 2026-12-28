package ba.ribolov.inbox.internal;

import ba.ribolov.billing.model.Payment;
import ba.ribolov.membership.model.Membership;
import ba.ribolov.people.model.PersonAccount;
import ba.ribolov.permits.internal.domain.PermitRequest;
import ba.ribolov.permits.model.Permit;
import ba.ribolov.rules.internal.domain.FishingBan;
import jakarta.persistence.*;
import java.time.Instant;
import java.util.UUID;

/** A receipt for one event on the current account link. The business records stay with their owners. */
@Entity
@Table(name = "notification_read", schema = "notifications")
class NotificationRead {
    @Id
    private UUID id;
    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "account_id", nullable = false, updatable = false)
    private PersonAccount account;
    @Enumerated(EnumType.STRING)
    @Column(nullable = false, updatable = false, length = 32)
    private AnglerInbox.Kind kind;
    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "membership_id", updatable = false)
    Membership membership;
    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "request_id", updatable = false)
    PermitRequest request;
    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "permit_id", updatable = false)
    Permit permit;
    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "payment_id", updatable = false)
    Payment payment;
    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "ban_id", updatable = false)
    FishingBan ban;
    @Column(name = "read_at", nullable = false, updatable = false)
    private Instant readAt;

    protected NotificationRead() {}

    NotificationRead(PersonAccount account, UUID id, AnglerInbox.Kind kind, Instant now) {
        this.id = id;
        this.account = account;
        this.kind = kind;
        this.readAt = now;
    }
}
