package ba.ribolov.permits.model;

import ba.ribolov.access.api.Role;
import ba.ribolov.access.model.RoleAssignment;
import ba.ribolov.organizations.model.Organization;
import ba.ribolov.people.model.Person;
import ba.ribolov.permits.internal.domain.PermitProduct;
import ba.ribolov.permits.internal.domain.PermitRequest;
import ba.ribolov.permits.internal.domain.ProductVersion;
import jakarta.persistence.*;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/**
 * An issued permit (DOZ-08). Its content never changes: the holder's name as it was when the permit was issued, the
 * product version with its coverage and terms, the period [startsAt, endsAt) and the agreed amount. Its only change is
 * revocation (DOZ-10), once and for good. A request keeps every permit of its chain of administrative replacements, of
 * which at most one is not revoked (DOZ-12, PODACI-02).
 */
@Entity
@org.hibernate.annotations.DynamicUpdate
@Table(name = "permit", schema = "permits")
public class Permit {
    /**
     * DOZ-10: a permit is issued or revoked; UPCOMING, VALID and EXPIRED follow from the time for a permit that was not
     * revoked. REVOKED comes first from the moment of revocation.
     */
    public enum State { UPCOMING, VALID, EXPIRED, REVOKED }
    public static final int MAX_REASON = 1000;

    @Id
    private UUID id;
    /** The number shown on the permit, unique across all issuers; it is not the identifier. */
    @Column(nullable = false, unique = true, length = 20, updatable = false)
    private String number;
    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "request_id", nullable = false, updatable = false, foreignKey = @ForeignKey(name = "fk_permit_request"))
    private PermitRequest request;
    /** The permit that this one replaces, revoked at the moment this one was issued; null for the first permit of a request. */
    @OneToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "replaces_id", unique = true, updatable = false, foreignKey = @ForeignKey(name = "fk_permit_replaces"))
    private Permit replaces;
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
    /** When the revocation took effect, by whom and why; all null while the permit is not revoked. */
    @Column(name = "revoked_at")
    private Instant revokedAt;
    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "revoked_by_id", foreignKey = @ForeignKey(name = "fk_permit_revoker"))
    private RoleAssignment revokedBy;
    @Column(name = "revocation_reason", length = MAX_REASON)
    private String revocationReason;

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

    /**
     * DOZ-12 and KP-17: the administrative replacement of a permit that the administrator has just revoked, on the same
     * request and payment, under the holder's name as corrected in the register. It keeps the product version, the end and
     * the amount, and starts when the replaced permit did or now, if that has passed, so that two documents are never
     * valid at once. The caller has checked that the identity is verified and that the obligation still pays for it.
     */
    public Permit(Permit replaced, String number, RoleAssignment administrator, Instant now) {
        this.replaces = Objects.requireNonNull(replaced);
        if (replaced.revokedAt == null || !replaced.revokedAt.equals(now) || replaced.revokedBy != administrator)
            throw new IllegalStateException("Zamjenjuje se dozvola koju administrator opoziva u istom koraku.");
        this.request = replaced.request;
        this.organization = replaced.organization;
        this.person = replaced.person;
        this.product = replaced.product;
        this.productVersion = replaced.productVersion;
        this.holderFirstName = person.getFirstName();
        this.holderLastName = person.getLastName();
        if (holderFirstName.equals(replaced.holderFirstName) && holderLastName.equals(replaced.holderLastName))
            throw new IllegalStateException("Ime i prezime u evidenciji su isti kao na dozvoli, pa zamjena nema šta da ispravi.");
        this.startsAt = replaced.startsAt.isAfter(now) ? replaced.startsAt : now;
        this.endsAt = replaced.endsAt;
        this.amount = replaced.amount;
        this.issuedBy = administrator;
        this.issuedAt = now;
        this.number = Objects.requireNonNull(number);
        this.id = UUID.randomUUID();
    }

    /**
     * DOZ-10 and DOZ-11: the administrator of the issuer revokes the permit from now on, with a reason. A permit that has
     * ended is not revoked, and a revocation is never undone.
     */
    public void revoke(RoleAssignment administrator, String reason, Instant now) {
        if (administrator == null || administrator.getRole() != Role.ASSOCIATION_ADMIN || administrator.getOrganization() == null
                || !administrator.getOrganization().getId().equals(organization.getId()))
            throw new IllegalArgumentException("Dozvolu opoziva administrator udruženja koje ju je izdalo.");
        if (revokedAt != null) throw new IllegalStateException("Dozvola je već opozvana.");
        if (!now.isBefore(endsAt)) throw new IllegalStateException("Dozvola je istekla, pa se više ne opoziva.");
        if (reason == null || reason.isBlank() || reason.strip().length() > MAX_REASON)
            throw new IllegalArgumentException("Unesite razlog opoziva, najviše " + MAX_REASON + " znakova.");
        this.revocationReason = reason.strip();
        this.revokedBy = administrator;
        this.revokedAt = now;
    }

    /** The state at the moment: revoked from its revocation on, otherwise by the period. */
    public State stateAt(Instant moment) {
        if (revokedAt != null && !moment.isBefore(revokedAt)) return State.REVOKED;
        if (moment.isBefore(startsAt)) return State.UPCOMING;
        return moment.isBefore(endsAt) ? State.VALID : State.EXPIRED;
    }

    public UUID getId() { return id; }
    public String getNumber() { return number; }
    public PermitRequest getRequest() { return request; }
    public Permit getReplaces() { return replaces; }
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
    public Instant getRevokedAt() { return revokedAt; }
    public RoleAssignment getRevokedBy() { return revokedBy; }
    public String getRevocationReason() { return revocationReason; }
}
