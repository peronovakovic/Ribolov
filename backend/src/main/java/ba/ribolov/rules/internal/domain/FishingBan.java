package ba.ribolov.rules.internal.domain;

import ba.ribolov.access.api.Role;
import ba.ribolov.access.model.RoleAssignment;
import ba.ribolov.organizations.model.Organization;
import ba.ribolov.waters.model.FishingArea;
import jakarta.persistence.*;
import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/**
 * A full fishing ban in one area, published by the association that manages it (POD-06). A published ban does not
 * change; it can only be lifted once, with a reason. A ban lifted before it starts never applies.
 */
@Entity
@org.springframework.modulith.NamedInterface("model")
@org.hibernate.annotations.DynamicUpdate
@Table(name = "fishing_ban", schema = "rules")
public class FishingBan {
    public static final int MAX_TEXT = 1000;

    @Id
    private UUID id;
    @jakarta.persistence.Version
    private Long version;
    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "area_id", nullable = false, updatable = false, foreignKey = @ForeignKey(name = "fk_ban_area"))
    private FishingArea area;
    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "organization_id", nullable = false, updatable = false, foreignKey = @ForeignKey(name = "fk_ban_organization"))
    private Organization organization;
    @Column(name = "starts_at", nullable = false, updatable = false)
    private Instant startsAt;
    /** The planned end; null until further notice. */
    @Column(name = "ends_at", updatable = false)
    private Instant endsAt;
    @Column(nullable = false, length = MAX_TEXT, updatable = false)
    private String reason;
    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "created_by_id", nullable = false, updatable = false, foreignKey = @ForeignKey(name = "fk_ban_author"))
    private RoleAssignment createdBy;
    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;
    @Column(name = "lifted_at")
    private Instant liftedAt;
    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "lifted_by_id", foreignKey = @ForeignKey(name = "fk_ban_lifted_by"))
    private RoleAssignment liftedBy;
    @Column(name = "lift_reason", length = MAX_TEXT)
    private String liftReason;

    protected FishingBan() {}

    /** A ban starts now or later and is never backdated; its end, when known, comes after its start. */
    public FishingBan(RoleAssignment administrator, FishingArea area, Instant startsAt, Instant endsAt, String reason, Instant now) {
        Objects.requireNonNull(administrator);
        this.organization = Objects.requireNonNull(administrator.getOrganization(), "organization");
        this.createdBy = administrator(administrator, organization);
        this.area = Objects.requireNonNull(area);
        if (startsAt == null || startsAt.isBefore(now)) throw new IllegalArgumentException("Zabrana ne može početi u prošlosti.");
        if (endsAt != null && !endsAt.isAfter(startsAt)) throw new IllegalArgumentException("Kraj zabrane mora biti poslije njenog početka.");
        this.reason = text(reason, "Unesite razlog zabrane, najviše " + MAX_TEXT + " znakova.");
        this.startsAt = startsAt;
        this.endsAt = endsAt;
        this.createdAt = Objects.requireNonNull(now);
        this.id = UUID.randomUUID();
    }

    /** Ends the ban now, or withdraws it if it has not started yet. It cannot be undone. */
    public void lift(RoleAssignment administrator, String reason, Instant now) {
        administrator(administrator, organization);
        if (liftedAt != null) throw new IllegalStateException("Zabrana je već ukinuta.");
        if (endsAt != null && !now.isBefore(endsAt)) throw new IllegalStateException("Zabrana je već istekla.");
        this.liftReason = text(reason, "Unesite razlog ukidanja, najviše " + MAX_TEXT + " znakova.");
        this.liftedAt = Objects.requireNonNull(now);
        this.liftedBy = administrator;
    }

    /** The end by the ban's own terms: when it was lifted, otherwise the planned end; null until further notice. */
    public Instant getEnd() {
        if (liftedAt == null) return endsAt;
        return liftedAt.isAfter(startsAt) ? liftedAt : startsAt;
    }
    /** Lifted before it started, so it never applied. */
    public boolean isWithdrawn() { return liftedAt != null && !liftedAt.isAfter(startsAt); }

    /** Only the administrator of the association that published the ban keeps it. */
    static RoleAssignment administrator(RoleAssignment assignment, Organization organization) {
        if (assignment == null || assignment.getRole() != Role.ASSOCIATION_ADMIN || assignment.getOrganization() == null
                || !assignment.getOrganization().getId().equals(organization.getId()))
            throw new IllegalArgumentException("Zabrane objavljuje i ukida administrator udruženja koje upravlja područjem.");
        return assignment;
    }
    private static String text(String value, String message) {
        if (value == null || value.isBlank() || value.strip().length() > MAX_TEXT) throw new IllegalArgumentException(message);
        return value.strip();
    }

    public UUID getId() { return id; }
    public Long getVersion() { return version; }
    public FishingArea getArea() { return area; }
    public Organization getOrganization() { return organization; }
    public Instant getStartsAt() { return startsAt; }
    public Instant getEndsAt() { return endsAt; }
    public String getReason() { return reason; }
    public RoleAssignment getCreatedBy() { return createdBy; }
    public Instant getCreatedAt() { return createdAt; }
    public Instant getLiftedAt() { return liftedAt; }
    public RoleAssignment getLiftedBy() { return liftedBy; }
    public String getLiftReason() { return liftReason; }
}
