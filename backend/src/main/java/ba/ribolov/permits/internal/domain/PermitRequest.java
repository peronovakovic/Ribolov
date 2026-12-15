package ba.ribolov.permits.internal.domain;

import ba.ribolov.access.api.Role;
import ba.ribolov.access.model.RoleAssignment;
import ba.ribolov.billing.model.Obligation;
import ba.ribolov.organizations.model.Organization;
import ba.ribolov.people.model.Person;
import jakarta.persistence.*;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.Objects;
import java.util.UUID;

/**
 * A request for a permit of one product version for one person (DOZ-04, DOZ-05). Staff of the issuing association
 * enter it as submitted, approve or reject it, and an approved request owes its price until the permit is issued.
 * The period and the amount are fixed when the request is entered and never change.
 */
@Entity
@org.hibernate.annotations.DynamicUpdate
@Table(name = "permit_request", schema = "permits")
public class PermitRequest {
    /**
     * SUBMITTED to APPROVED to ISSUED; SUBMITTED may be REJECTED; SUBMITTED, and APPROVED while unpaid, may be CANCELLED.
     * A paid APPROVED request is CLOSED_WITHOUT_ISSUE once the full refund of its payment is executed (DOZ-05).
     */
    public enum Status { SUBMITTED, APPROVED, ISSUED, REJECTED, CANCELLED, CLOSED_WITHOUT_ISSUE }
    /** ON_DATE starts at midnight of the first day; AT_ISSUE starts when the permit is issued, on the first day. */
    public enum StartMode { ON_DATE, AT_ISSUE }
    public static final ZoneId BUSINESS_ZONE = ZoneId.of("Europe/Sarajevo");

    @Id
    private UUID id;
    @jakarta.persistence.Version
    private Long version;
    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "organization_id", nullable = false, updatable = false, foreignKey = @ForeignKey(name = "fk_request_organization"))
    private Organization organization;
    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "person_id", nullable = false, updatable = false, foreignKey = @ForeignKey(name = "fk_request_person"))
    private Person person;
    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "product_version_id", nullable = false, updatable = false, foreignKey = @ForeignKey(name = "fk_request_version"))
    private ProductVersion productVersion;
    @Enumerated(EnumType.STRING)
    @Column(name = "start_mode", nullable = false, length = 20, updatable = false)
    private StartMode startMode;
    @Column(name = "first_day", nullable = false, updatable = false)
    private LocalDate firstDay;
    @Column(name = "ends_at", nullable = false, updatable = false)
    private Instant endsAt;
    @Column(nullable = false, precision = 10, scale = 2, updatable = false)
    private BigDecimal amount;
    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    private Status status;
    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "submitted_by_id", nullable = false, updatable = false, foreignKey = @ForeignKey(name = "fk_request_submitter"))
    private RoleAssignment submittedBy;
    @Column(name = "submitted_at", nullable = false, updatable = false)
    private Instant submittedAt;
    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "approved_by_id", foreignKey = @ForeignKey(name = "fk_request_approver"))
    private RoleAssignment approvedBy;
    @Column(name = "approved_at")
    private Instant approvedAt;
    @Column(name = "payment_due_at")
    private Instant paymentDueAt;
    @OneToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "obligation_id", unique = true, foreignKey = @ForeignKey(name = "fk_request_obligation"))
    private Obligation obligation;
    /** Who rejected, cancelled or closed the request, when and why. */
    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "closed_by_id", foreignKey = @ForeignKey(name = "fk_request_closer"))
    private RoleAssignment closedBy;
    @Column(name = "closed_at")
    private Instant closedAt;
    @Column(name = "close_reason", length = 1000)
    private String closeReason;

    protected PermitRequest() {}

    /** Entered by staff of the issuing association; the caller has computed the period from the product's duration. */
    public PermitRequest(RoleAssignment staff, Person person, ProductVersion productVersion, StartMode startMode, LocalDate firstDay,
            Instant endsAt, Instant now) {
        this.productVersion = Objects.requireNonNull(productVersion);
        if (!productVersion.isPublished()) throw new IllegalArgumentException("Zahtjev se odnosi na objavljenu verziju proizvoda.");
        this.organization = productVersion.getProduct().getOrganization();
        this.submittedBy = staff(staff, organization);
        this.person = Objects.requireNonNull(person);
        this.startMode = Objects.requireNonNull(startMode);
        this.firstDay = Objects.requireNonNull(firstDay);
        this.endsAt = Objects.requireNonNull(endsAt);
        if (!endsAt.isAfter(midnight(firstDay))) throw new IllegalArgumentException("Kraj dozvole mora biti poslije njenog početka.");
        this.amount = productVersion.getPrice();
        this.status = Status.SUBMITTED;
        this.submittedAt = Objects.requireNonNull(now);
        this.id = UUID.randomUUID();
    }

    /** Approval opens the obligation, which the request keeps until the permit is issued. */
    public void approve(RoleAssignment staff, Obligation obligation, Instant paymentDueAt, Instant now) {
        var author = staff(staff, organization);
        if (status != Status.SUBMITTED) throw new IllegalStateException("Odobrava se samo podnesen zahtjev. Osvježite pregled.");
        this.obligation = Objects.requireNonNull(obligation);
        this.paymentDueAt = Objects.requireNonNull(paymentDueAt);
        this.approvedBy = author;
        this.approvedAt = Objects.requireNonNull(now);
        this.status = Status.APPROVED;
    }

    public void reject(RoleAssignment staff, String reason, Instant now) {
        if (status != Status.SUBMITTED) throw new IllegalStateException("Odbija se samo podnesen zahtjev. Osvježite pregled.");
        close(staff, reason, now, Status.REJECTED);
    }

    /** The caller closes the obligation of an approved request first, which fails when a payment settles it. */
    public void cancel(RoleAssignment staff, String reason, Instant now) {
        if (status != Status.SUBMITTED && status != Status.APPROVED)
            throw new IllegalStateException("Otkazuje se samo podnesen ili odobren zahtjev. Osvježite pregled.");
        close(staff, reason, now, Status.CANCELLED);
    }

    /**
     * DOZ-05 and KP-44: the administrator closes a paid request without a permit once the full refund of its payment is
     * executed. The caller has closed the obligation with the refund.
     */
    public void closeWithoutIssue(RoleAssignment administrator, String reason, Instant now) {
        if (status != Status.APPROVED) throw new IllegalStateException("Bez izdavanja se zatvara samo odobren zahtjev. Osvježite pregled.");
        if (staff(administrator, organization).getRole() != Role.ASSOCIATION_ADMIN)
            throw new IllegalArgumentException("Zahtjev poslije povrata zatvara administrator udruženja.");
        close(administrator, reason, now, Status.CLOSED_WITHOUT_ISSUE);
    }

    /** Marks the request fulfilled by the permit that was issued for it. */
    public void issued() {
        if (status != Status.APPROVED) throw new IllegalStateException("Dozvola se izdaje za odobren zahtjev. Osvježite pregled.");
        this.status = Status.ISSUED;
    }

    private void close(RoleAssignment staff, String reason, Instant now, Status outcome) {
        var author = staff(staff, organization);
        if (reason == null || reason.isBlank() || reason.strip().length() > 1000)
            throw new IllegalArgumentException("Unesite razlog, najviše 1000 znakova.");
        this.closeReason = reason.strip();
        this.closedBy = author;
        this.closedAt = Objects.requireNonNull(now);
        this.status = outcome;
    }

    /** Requests are entered and decided by the administrator or an operator of the issuing association. */
    public static RoleAssignment staff(RoleAssignment assignment, Organization organization) {
        if (assignment == null || (assignment.getRole() != Role.ASSOCIATION_ADMIN && assignment.getRole() != Role.OPERATOR)
                || assignment.getOrganization() == null || !assignment.getOrganization().getId().equals(organization.getId()))
            throw new IllegalArgumentException("Zahtjeve za dozvole vodi administrator ili operater udruženja koje izdaje dozvolu.");
        return assignment;
    }
    public static Instant midnight(LocalDate day) { return day.atStartOfDay(BUSINESS_ZONE).toInstant(); }

    /** The start of an ON_DATE request; for AT_ISSUE the start is known only when the permit is issued. */
    public Instant plannedStart() { return startMode == StartMode.ON_DATE ? midnight(firstDay) : null; }
    /** The day after the last day of the permit. */
    public LocalDate endDay() { return LocalDate.ofInstant(endsAt, BUSINESS_ZONE); }

    public UUID getId() { return id; }
    public Long getVersion() { return version; }
    public Organization getOrganization() { return organization; }
    public Person getPerson() { return person; }
    public ProductVersion getProductVersion() { return productVersion; }
    public StartMode getStartMode() { return startMode; }
    public LocalDate getFirstDay() { return firstDay; }
    public Instant getEndsAt() { return endsAt; }
    public BigDecimal getAmount() { return amount; }
    public Status getStatus() { return status; }
    public RoleAssignment getSubmittedBy() { return submittedBy; }
    public Instant getSubmittedAt() { return submittedAt; }
    public RoleAssignment getApprovedBy() { return approvedBy; }
    public Instant getApprovedAt() { return approvedAt; }
    public Instant getPaymentDueAt() { return paymentDueAt; }
    public Obligation getObligation() { return obligation; }
    public RoleAssignment getClosedBy() { return closedBy; }
    public Instant getClosedAt() { return closedAt; }
    public String getCloseReason() { return closeReason; }
}
