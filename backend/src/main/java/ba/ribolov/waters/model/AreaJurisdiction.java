package ba.ribolov.waters.model;

import ba.ribolov.organizations.model.Organization;
import ba.ribolov.organizations.model.OrganizationType;
import jakarta.persistence.*;
import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/** Time-bound management of one area by one association; closed periods stay as history. */
@Entity
@org.hibernate.annotations.DynamicUpdate
@Table(name = "area_jurisdiction", schema = "waters")
public class AreaJurisdiction {
    @Id
    private UUID id;
    @Version
    private Long version;
    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "area_id", nullable = false, updatable = false, foreignKey = @ForeignKey(name = "fk_jurisdiction_area"))
    private FishingArea area;
    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "organization_id", nullable = false, updatable = false, foreignKey = @ForeignKey(name = "fk_jurisdiction_organization"))
    private Organization organization;
    @Column(name = "valid_from", nullable = false, updatable = false)
    private Instant validFrom;
    @Column(name = "valid_until")
    private Instant validUntil;
    @Column(nullable = false, length = 500, updatable = false)
    private String basis;

    protected AreaJurisdiction() {}

    public AreaJurisdiction(FishingArea area, Organization organization, Instant validFrom, Instant validUntil, String basis) {
        this.area = Objects.requireNonNull(area);
        this.organization = Objects.requireNonNull(organization);
        this.validFrom = Objects.requireNonNull(validFrom);
        if (organization.getType() != OrganizationType.ASSOCIATION || !organization.isActive())
            throw new IllegalArgumentException("Nadležnost nad područjem može imati samo aktivno udruženje.");
        if (validUntil != null && !validUntil.isAfter(validFrom))
            throw new IllegalArgumentException("Kraj nadležnosti mora biti poslije početka.");
        if (basis == null || basis.isBlank() || basis.strip().length() > 500)
            throw new IllegalArgumentException("Unesite osnov nadležnosti, najviše 500 znakova.");
        this.id = UUID.randomUUID();
        this.validUntil = validUntil;
        this.basis = basis.strip();
        area.addJurisdiction(this);
    }

    public void endAt(Instant end) {
        Objects.requireNonNull(end);
        if (!end.isAfter(validFrom) || (validUntil != null && end.isAfter(validUntil)))
            throw new IllegalArgumentException("Nadležnost se može samo skratiti na neprazan period.");
        validUntil = end;
    }

    public boolean includes(Instant instant) {
        return !instant.isBefore(validFrom) && (validUntil == null || instant.isBefore(validUntil));
    }

    public UUID getId() { return id; }
    public Long getVersion() { return version; }
    public FishingArea getArea() { return area; }
    public Organization getOrganization() { return organization; }
    public Instant getValidFrom() { return validFrom; }
    public Instant getValidUntil() { return validUntil; }
    public String getBasis() { return basis; }
}
