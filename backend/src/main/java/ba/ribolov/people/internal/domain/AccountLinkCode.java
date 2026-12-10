package ba.ribolov.people.internal.domain;

import jakarta.persistence.*;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.time.Instant;
import java.util.HexFormat;
import java.util.Objects;
import java.util.UUID;

/**
 * A six-digit code sent to the invited address before an account is connected. It proves that the
 * person signed in now still reads that mailbox. Only a digest is stored, and only the latest code
 * of one identity counts.
 */
@Entity
@org.hibernate.annotations.DynamicUpdate
@Table(name = "account_link_code", schema = "people")
public class AccountLinkCode {
    public static final Duration VALIDITY = Duration.ofMinutes(10);
    public static final Duration RESEND_AFTER = Duration.ofSeconds(60);
    public static final int MAX_ATTEMPTS = 5;

    @Id
    private UUID id;
    @Version
    private Long version;
    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "invitation_id", nullable = false, updatable = false, foreignKey = @ForeignKey(name = "fk_account_link_code_invitation"))
    private AccountInvitation invitation;
    // External OIDC identity that asked for the code, not a relation to another local entity.
    @Column(nullable = false, length = 500, updatable = false)
    private String issuer;
    @Column(nullable = false, length = 255, updatable = false)
    private String subject;
    @Column(name = "code_hash", nullable = false, length = 64, updatable = false)
    private String codeHash;
    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;
    @Column(name = "expires_at", nullable = false, updatable = false)
    private Instant expiresAt;
    @Column(nullable = false)
    private int attempts;
    @Column(name = "used_at")
    private Instant usedAt;

    protected AccountLinkCode() {}

    public AccountLinkCode(UUID id, AccountInvitation invitation, String issuer, String subject, String code, Instant now) {
        this.id = Objects.requireNonNull(id);
        this.invitation = Objects.requireNonNull(invitation);
        this.issuer = Objects.requireNonNull(issuer);
        this.subject = Objects.requireNonNull(subject);
        if (!wellFormed(code)) throw new IllegalArgumentException("Kod mora imati šest cifara.");
        this.codeHash = hash(id, code);
        this.createdAt = Objects.requireNonNull(now);
        this.expiresAt = now.plus(VALIDITY);
    }

    public static boolean wellFormed(String code) { return code != null && code.matches("[0-9]{6}"); }

    /** The code id is part of the hashed text, so equal codes never have equal digests. */
    public static String hash(UUID id, String code) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(("ribolov-account-link-code-v1:" + id + ":" + code).getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 unavailable", e);
        }
    }

    public boolean usableAt(Instant now) { return usedAt == null && attempts < MAX_ATTEMPTS && now.isBefore(expiresAt); }

    public boolean matches(String code) {
        return wellFormed(code) && MessageDigest.isEqual(codeHash.getBytes(StandardCharsets.US_ASCII),
                hash(id, code).getBytes(StandardCharsets.US_ASCII));
    }

    public void failed() {
        if (usedAt != null || attempts >= MAX_ATTEMPTS) throw new IllegalStateException("Kod više nije važeći.");
        attempts++;
    }

    public void use(Instant now) {
        if (!usableAt(now)) throw new IllegalStateException("Kod više nije važeći.");
        usedAt = now;
    }

    public int remainingAttempts() { return MAX_ATTEMPTS - attempts; }

    public UUID getId() { return id; }
    public Long getVersion() { return version; }
    public AccountInvitation getInvitation() { return invitation; }
    public String getIssuer() { return issuer; }
    public String getSubject() { return subject; }
    public String getCodeHash() { return codeHash; }
    public Instant getCreatedAt() { return createdAt; }
    public Instant getExpiresAt() { return expiresAt; }
    public int getAttempts() { return attempts; }
    public Instant getUsedAt() { return usedAt; }
}
