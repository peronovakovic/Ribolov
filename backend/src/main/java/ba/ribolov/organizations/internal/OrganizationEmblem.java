package ba.ribolov.organizations.internal;

import ba.ribolov.organizations.model.Organization;
import jakarta.persistence.*;
import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/** The emblem of one organization; kept apart so that reading an organization never loads the image. */
@Entity
@Table(name = "organization_emblem", schema = "organizations")
class OrganizationEmblem {
    static final int MAX_BYTES = 262_144;

    @Id
    @Column(name = "organization_id")
    private UUID organizationId;
    @MapsId
    @OneToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "organization_id")
    private Organization organization;
    @Version
    private Long version;
    @Column(name = "content_type", nullable = false, length = 20)
    private String contentType;
    @Column(nullable = false, length = MAX_BYTES)
    private byte[] content;
    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    protected OrganizationEmblem() {}

    OrganizationEmblem(Organization organization, String contentType, byte[] content, Instant now) {
        this.organization = Objects.requireNonNull(organization);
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
