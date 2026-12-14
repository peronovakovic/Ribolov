package ba.ribolov.permits.internal.domain;

import ba.ribolov.access.model.RoleAssignment;
import ba.ribolov.organizations.model.Organization;
import ba.ribolov.people.model.Person;
import jakarta.persistence.*;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/**
 * An issued permit (DOZ-08). Its content never changes: the holder's name as it was when the permit was issued, the
 * product version with its coverage and terms, the period [startsAt, endsAt) and the agreed amount.
 */
@Entity
@Table(name = "permit", schema = "permits")
public class Permit {
    @Id
    private UUID id;
    /** The number shown on the permit, unique across all issuers; it is not the identifier. */
    @Column(nullable = false, unique = true, length = 20, updatable = false)
    private String number;
    @OneToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "request_id", nullable = false, unique = true, updatable = false, foreignKey = @ForeignKey(name = "fk_permit_request"))
    private PermitRequest request;
    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "organization_id", nullable = false, updatable = false, foreignKey = @ForeignKey(name = "fk_permit_organization"))
    private Organization organization;
    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "person_id", nullable = false, updatable = false, foreignKey = @ForeignKey(name = "fk_permit_person"))
    private Person person;
    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "product_id", nullable = false, updatable = false, foreignKey = @ForeignKey(name = "fk_permit_product"))
    private PermitProduct product;
    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "product_version_id", nullable = false, updatable = false, foreignKey = @ForeignKey(name = "fk_permit_version"))
    private ProductVersion productVersion;
    @Column(name = "holder_first_name", nullable = false, length = 100, updatable = false)
    private String holderFirstName;
    @Column(name = "holder_last_name", nullable = false, length = 100, updatable = false)
    private String holderLastName;
    @Column(name = "starts_at", nullable = false, updatable = false)
    private Instant startsAt;
    @Column(name = "ends_at", nullable = false, updatable = false)
    private Instant endsAt;
    @Column(nullable = false, precision = 10, scale = 2, updatable = false)
    private BigDecimal amount;
    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "issued_by_id", nullable = false, updatable = false, foreignKey = @ForeignKey(name = "fk_permit_issuer"))
    private RoleAssignment issuedBy;
    @Column(name = "issued_at", nullable = false, updatable = false)
    private Instant issuedAt;

    protected Permit() {}

    /**
     * Issues the permit of an approved request and marks the request fulfilled. The caller has checked the conditions
     * again and that the obligation is settled or exempted (DOZ-07).
     */
    public Permit(PermitRequest request, String number, RoleAssignment staff, Instant now) {
        this.request = Objects.requireNonNull(request);
        this.issuedBy = PermitRequest.staff(staff, request.getOrganization());
        this.issuedAt = Objects.requireNonNull(now);
        this.number = Objects.requireNonNull(number);
        this.organization = request.getOrganization();
        this.person = request.getPerson();
        this.productVersion = request.getProductVersion();
        this.product = productVersion.getProduct();
        this.holderFirstName = person.getFirstName();
        this.holderLastName = person.getLastName();
        // A permit for a day that has begun starts when it is issued; a later one at midnight of its first day.
        this.startsAt = request.getStartMode() == PermitRequest.StartMode.AT_ISSUE ? now : request.plannedStart();
        this.endsAt = request.getEndsAt();
        if (startsAt.isBefore(now)) throw new IllegalStateException("Prvi dan dozvole je prošao, pa se dozvola ne izdaje s izmijenjenim periodom. "
                + "Potreban je novi zahtjev.");
        if (!endsAt.isAfter(startsAt)) throw new IllegalStateException("Period dozvole je istekao prije izdavanja. Potreban je novi zahtjev.");
        this.amount = request.getAmount();
        this.id = UUID.randomUUID();
        request.issued();
    }

    public UUID getId() { return id; }
    public String getNumber() { return number; }
    public PermitRequest getRequest() { return request; }
    public Organization getOrganization() { return organization; }
    public Person getPerson() { return person; }
    public PermitProduct getProduct() { return product; }
    public ProductVersion getProductVersion() { return productVersion; }
    public String getHolderFirstName() { return holderFirstName; }
    public String getHolderLastName() { return holderLastName; }
    public Instant getStartsAt() { return startsAt; }
    public Instant getEndsAt() { return endsAt; }
    public BigDecimal getAmount() { return amount; }
    public RoleAssignment getIssuedBy() { return issuedBy; }
    public Instant getIssuedAt() { return issuedAt; }
}
