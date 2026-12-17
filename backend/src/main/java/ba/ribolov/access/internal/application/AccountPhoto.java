package ba.ribolov.access.internal.application;

import ba.ribolov.access.model.ApplicationUser;
import jakarta.persistence.*;
import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/** The photo of one account; kept apart so that reading an account never loads the image. */
@Entity
@Table(name = "account_photo", schema = "access")
class AccountPhoto {
    static final int MAX_BYTES = 262_144;

    @Id
    @Column(name = "user_id")
    private UUID userId;
    @MapsId
    @OneToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "user_id")
    private ApplicationUser user;
    @Version
    private Long version;
    @Column(name = "content_type", nullable = false, length = 20)
    private String contentType;
    @Column(nullable = false, length = MAX_BYTES)
    private byte[] content;
    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    protected AccountPhoto() {}

    AccountPhoto(ApplicationUser user, String contentType, byte[] content, Instant now) {
        this.user = Objects.requireNonNull(user);
        replace(contentType, content, now);
    }

    void replace(String contentType, byte[] content, Instant now) {
        this.contentType = Objects.requireNonNull(contentType);
        this.content = content.clone();
        this.updatedAt = Objects.requireNonNull(now);
    }

    String getContentType() { return contentType; }
    byte[] getContent() { return content.clone(); }
    Instant getUpdatedAt() { return updatedAt; }
}
