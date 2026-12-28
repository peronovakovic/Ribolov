package ba.ribolov.inbox.internal;

import ba.ribolov.billing.model.Payment;
import ba.ribolov.membership.model.Membership;
import ba.ribolov.permits.model.Permit;
import jakarta.persistence.*;
import java.time.Instant;
import java.util.UUID;

/** PostgreSQL enqueues these in the source transaction. Only delivery state is mutable. */
@Entity
@Table(name = "angler_email", schema = "notifications")
class AnglerEmail {
    static final int MAX_ATTEMPTS = 5;

    @Id
    UUID id;
    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "contact_id", nullable = false, updatable = false)
    AnglerContact contact;
    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 32, updatable = false)
    AnglerInbox.Kind kind;
    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "membership_id", updatable = false)
    private Membership membership;
    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "payment_id", updatable = false)
    private Payment payment;
    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "permit_id", updatable = false)
    private Permit permit;
    @Column(nullable = false)
    private int attempts;
    @Column(name = "next_attempt_at", nullable = false)
    private Instant nextAttemptAt;
    @Column(name = "sent_at")
    private Instant sentAt;
    @Column(name = "skipped_at")
    private Instant skippedAt;

    protected AnglerEmail() {}

    void skip(Instant now) { skippedAt = now; }

    void sent(Instant now) {
        attempts++;
        sentAt = now;
    }

    boolean failed(Instant now) {
        attempts++;
        if (attempts >= MAX_ATTEMPTS) return true;
        nextAttemptAt = now.plusSeconds(60L << (attempts - 1));
        return false;
    }
}
