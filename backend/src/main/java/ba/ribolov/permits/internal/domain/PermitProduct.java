package ba.ribolov.permits.internal.domain;

import ba.ribolov.access.api.Role;
import ba.ribolov.access.model.RoleAssignment;
import ba.ribolov.organizations.model.Organization;
import jakarta.persistence.*;
import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/**
 * A permit product of one issuing association. Its name, price, duration and coverage live in its
 * versions; a published version never changes. A retired product is no longer offered, and its history stays.
 */
@Entity
@org.hibernate.annotations.DynamicUpdate
@Table(name = "permit_product", schema = "permits")
public class PermitProduct {
    @Id
    private UUID id;
    @jakarta.persistence.Version
    private Long version;
    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "organization_id", nullable = false, updatable = false, foreignKey = @ForeignKey(name = "fk_product_organization"))
    private Organization organization;
    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "created_by_id", nullable = false, updatable = false, foreignKey = @ForeignKey(name = "fk_product_author"))
    private RoleAssignment createdBy;
    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;
    @Column(name = "retired_at")
    private Instant retiredAt;
    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "retired_by_id", foreignKey = @ForeignKey(name = "fk_product_retired_by"))
    private RoleAssignment retiredBy;

    protected PermitProduct() {}

    public PermitProduct(RoleAssignment administrator, Instant now) {
        Objects.requireNonNull(administrator);
        this.organization = Objects.requireNonNull(administrator.getOrganization(), "organization");
        this.createdBy = administrator(administrator, organization);
        this.createdAt = Objects.requireNonNull(now);
        this.id = UUID.randomUUID();
    }

    /** Takes the product out of new sales for good. */
    public void retire(RoleAssignment administrator, Instant now) {
        administrator(administrator, organization);
        if (retiredAt != null) throw new IllegalStateException("Proizvod je već povučen iz prodaje.");
        retiredAt = Objects.requireNonNull(now);
        retiredBy = administrator;
    }

    /** Only the administrator of the issuing association keeps its catalog. */
    static RoleAssignment administrator(RoleAssignment assignment, Organization organization) {
        if (assignment == null || assignment.getRole() != Role.ASSOCIATION_ADMIN || assignment.getOrganization() == null
                || !assignment.getOrganization().getId().equals(organization.getId()))
            throw new IllegalArgumentException("Katalog dozvola uređuje administrator udruženja koje izdaje dozvolu.");
        return assignment;
    }

    public boolean isRetired() { return retiredAt != null; }
    public UUID getId() { return id; }
    public Long getVersion() { return version; }
    public Organization getOrganization() { return organization; }
    public RoleAssignment getCreatedBy() { return createdBy; }
    public Instant getCreatedAt() { return createdAt; }
    public Instant getRetiredAt() { return retiredAt; }
    public RoleAssignment getRetiredBy() { return retiredBy; }
}
