package ba.ribolov.people.internal.domain;

import ba.ribolov.access.model.RoleAssignment;
import ba.ribolov.organizations.model.Organization;
import ba.ribolov.people.model.IdentityStatus;
import ba.ribolov.people.model.Person;
import ba.ribolov.people.model.PersonAccount;
import ba.ribolov.people.model.PersonRegistration;
import jakarta.persistence.*;
import java.time.Duration;
import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/**
 * A one-time invitation, sent by association staff after an identity check, for a person to connect
 * their own portal account. Only the digest of the link is stored; the row is also its delivery queue.
 */
@Entity
@org.hibernate.annotations.DynamicUpdate
@Table(name = "account_invitation", schema = "people")
public class AccountInvitation {
    public static final Duration VALIDITY = Duration.ofHours(48);

    @Id
    private UUID id;
    @Version
    private Long version;
    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "person_id", nullable = false, updatable = false, foreignKey = @ForeignKey(name = "fk_account_invitation_person"))
    private Person person;
    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "organization_id", nullable = false, updatable = false, foreignKey = @ForeignKey(name = "fk_account_invitation_organization"))
    private Organization organization;
    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "invited_by_id", nullable = false, updatable = false, foreignKey = @ForeignKey(name = "fk_account_invitation_author"))
    private RoleAssignment invitedBy;
    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "accepted_account_id", foreignKey = @ForeignKey(name = "fk_account_invitation_account"))
    private PersonAccount acceptedAccount;
    @Column(nullable = false, length = 254, updatable = false)
    private String email;
    @Column(name = "token_hash", nullable = false, length = 64, unique = true, updatable = false)
    private String tokenHash;
    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;
    @Column(name = "expires_at", nullable = false, updatable = false)
    private Instant expiresAt;
    @Column(name = "accepted_at")
    private Instant acceptedAt;
    @Column(name = "revoked_at")
    private Instant revokedAt;
    @Column(name = "sent_at")
    private Instant sentAt;
    @Column(nullable = false)
    private int attempts;
    @Column(name = "next_attempt_at", nullable = false)
    private Instant nextAttemptAt;
    @Column(name = "delivery_failure", length = 30)
    private String deliveryFailure;

    protected AccountInvitation() {}

    public AccountInvitation(UUID id, Person person, RoleAssignment invitedBy, String email, String tokenHash, Instant now) {
        this.id = Objects.requireNonNull(id);
        this.person = Objects.requireNonNull(person);
        this.invitedBy = PersonRegistration.requireStaff(invitedBy);
        this.organization = invitedBy.getOrganization();
        this.tokenHash = Objects.requireNonNull(tokenHash);
        this.createdAt = Objects.requireNonNull(now);
        // The account must belong to the individual whose identity staff confirmed in person.
        if (person.getIdentityStatus() != IdentityStatus.VERIFIED)
            throw new IllegalStateException("Prije poziva potvrdite identitet osobe.");
        this.email = Person.normalizeEmail(email);
        this.expiresAt = now.plus(VALIDITY);
        this.nextAttemptAt = now;
    }

    public boolean pendingAt(Instant now) { return acceptedAt == null && revokedAt == null && now.isBefore(expiresAt); }

    /** An invitation loses effect when its author is no longer staff or the person's identity data changed. */
    public boolean authorizesAt(Instant now) {
        return invitedBy.isActiveAt(now) && organization.isActive()
                && invitedBy.getOrganization().getId().equals(organization.getId())
                && person.getIdentityStatus() == IdentityStatus.VERIFIED;
    }

    public void accept(PersonAccount account, Instant now) {
        if (!pendingAt(now)) throw new IllegalStateException("Poziv više nije važeći.");
        acceptedAccount = Objects.requireNonNull(account);
        acceptedAt = now;
    }

    /** Also closes an expired invitation, so a new one can be issued for the same person. */
    public void revoke(Instant now) {
        if (acceptedAt != null || revokedAt != null) throw new IllegalStateException("Poziv više nije na čekanju.");
        revokedAt = now;
    }

    public void delivered(Instant now) { attempts++; sentAt = now; deliveryFailure = null; }
    public void failed(Instant now) {
        attempts++;
        deliveryFailure = "DELIVERY_FAILED";
        nextAttemptAt = now.plusSeconds(Math.min(3600, 60L << Math.min(attempts, 6)));
    }

    public String status(Instant now) {
        if (acceptedAt != null) return "ACCEPTED";
        if (revokedAt != null) return "REVOKED";
        return now.isBefore(expiresAt) ? "PENDING" : "EXPIRED";
    }

    public UUID getId() { return id; }
    public Long getVersion() { return version; }
    public Person getPerson() { return person; }
    public Organization getOrganization() { return organization; }
    public RoleAssignment getInvitedBy() { return invitedBy; }
    public PersonAccount getAcceptedAccount() { return acceptedAccount; }
    public String getEmail() { return email; }
    public String getTokenHash() { return tokenHash; }
    public Instant getCreatedAt() { return createdAt; }
    public Instant getExpiresAt() { return expiresAt; }
    public Instant getAcceptedAt() { return acceptedAt; }
    public Instant getRevokedAt() { return revokedAt; }
    public Instant getSentAt() { return sentAt; }
    public int getAttempts() { return attempts; }
    public String getDeliveryFailure() { return deliveryFailure; }
}
