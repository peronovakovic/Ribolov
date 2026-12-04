package ba.ribolov.access.internal.domain;

import ba.ribolov.access.model.*;
import ba.ribolov.access.api.Role;
import ba.ribolov.waters.model.FishingArea;
import jakarta.persistence.*;
import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/**
 * Lets one warden assignment work in one area. It is in effect only while the assignment and the
 * jurisdiction of the warden's association over the area are in effect as well.
 */
@Entity
@org.hibernate.annotations.DynamicUpdate
@Table(name = "territorial_authorization", schema = "access")
public class TerritorialAuthorization {
    @Id
    private UUID id;
    @Version
    private Long version;
    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "assignment_id", nullable = false, updatable = false, foreignKey = @ForeignKey(name = "fk_territory_assignment"))
    private RoleAssignment assignment;
    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "area_id", nullable = false, updatable = false, foreignKey = @ForeignKey(name = "fk_territory_area"))
    private FishingArea area;
    @Column(name = "valid_from", nullable = false, updatable = false)
    private Instant validFrom;
    @Column(name = "valid_until", updatable = false)
    private Instant validUntil;
    @Column(name = "revoked_at")
    private Instant revokedAt;

    protected TerritorialAuthorization() {}

    public TerritorialAuthorization(RoleAssignment assignment, FishingArea area, Instant validFrom, Instant validUntil) {
        this.assignment = Objects.requireNonNull(assignment);
        this.area = Objects.requireNonNull(area);
        this.validFrom = Objects.requireNonNull(validFrom);
        if (assignment.getRole() != Role.WARDEN)
            throw new IllegalArgumentException("Teritorijalno ovlaštenje dodjeljuje se samo ribočuvaru.");
        if (validUntil != null && !validUntil.isAfter(validFrom))
            throw new IllegalArgumentException("Kraj ovlaštenja mora biti poslije početka.");
        this.id = UUID.randomUUID();
        this.validUntil = validUntil;
    }

    /** Covers only this record's own period and revocation, not the role or the jurisdiction. */
    public boolean includes(Instant instant) {
        return !instant.isBefore(validFrom) && (validUntil == null || instant.isBefore(validUntil))
                && (revokedAt == null || instant.isBefore(revokedAt));
    }

    public void revoke(Instant at) {
        Objects.requireNonNull(at);
        if (revokedAt != null) throw new IllegalStateException("Ovlaštenje je već opozvano.");
        revokedAt = at;
    }

    public UUID getId() { return id; }
    public Long getVersion() { return version; }
    public RoleAssignment getAssignment() { return assignment; }
    public FishingArea getArea() { return area; }
    public Instant getValidFrom() { return validFrom; }
    public Instant getValidUntil() { return validUntil; }
    public Instant getRevokedAt() { return revokedAt; }
}
