package ba.ribolov.billing.model;

import ba.ribolov.access.model.RoleAssignment;
import ba.ribolov.organizations.model.Organization;
import jakarta.persistence.*;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Objects;
import java.util.UUID;

/**
 * The full refund of one payment (UPL-07, ODL-14). The system moves no money: the administrator records that the money
 * is asked back, approves or rejects that, and records the payout that was actually made with its date and the
 * reference of the outgoing transfer or cash voucher. The request itself never changes. While a refund is requested,
 * approved or executed, its payment is not returned again and not reversed (KP-18).
 */
@Entity
@org.hibernate.annotations.DynamicUpdate
@Table(name = "refund", schema = "billing")
public class Refund {
    /** REQUESTED to APPROVED to EXECUTED; a requested refund may be REJECTED instead. */
    public enum Status { REQUESTED, APPROVED, EXECUTED, REJECTED }

    @Id
    private UUID id;
    @Version
    private Long version;
    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "organization_id", nullable = false, updatable = false, foreignKey = @ForeignKey(name = "fk_refund_organization"))
    private Organization organization;
    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "payment_id", nullable = false, updatable = false, foreignKey = @ForeignKey(name = "fk_refund_payment"))
    private Payment payment;
    @Column(nullable = false, precision = 10, scale = 2, updatable = false)
    private BigDecimal amount;
    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    private Status status;
    @Column(nullable = false, length = 1000, updatable = false)
    private String reason;
    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "requested_by_id", nullable = false, updatable = false, foreignKey = @ForeignKey(name = "fk_refund_requester"))
    private RoleAssignment requestedBy;
    @Column(name = "requested_at", nullable = false, updatable = false)
    private Instant requestedAt;
    /** Who approved or rejected the refund, and when. */
    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "decided_by_id", foreignKey = @ForeignKey(name = "fk_refund_decider"))
    private RoleAssignment decidedBy;
    @Column(name = "decided_at")
    private Instant decidedAt;
    @Column(name = "rejection_reason", length = 1000)
    private String rejectionReason;
    /** The payout: how and on which day the money was returned, and the reference of the transfer or cash voucher. */
    @Enumerated(EnumType.STRING)
    @Column(length = 20)
    private Payment.Method method;
    @Column(name = "paid_on")
    private LocalDate paidOn;
    @Column(length = 100)
    private String reference;
    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "executed_by_id", foreignKey = @ForeignKey(name = "fk_refund_executor"))
    private RoleAssignment executedBy;
    @Column(name = "executed_at")
    private Instant executedAt;

    protected Refund() {}

    /**
     * Asks for the full amount of a payment back. The caller makes sure that the payment still settles its obligation and
     * that no other refund of it is open or executed.
     */
    public Refund(Payment payment, RoleAssignment administrator, String reason, Instant now) {
        this.payment = Objects.requireNonNull(payment);
        if (payment.isReversed()) throw new IllegalStateException("Uplata je stornirana, pa se ne vraća.");
        this.organization = payment.getOrganization();
        this.requestedBy = Staff.administrator(administrator, organization);
        this.reason = Staff.reason(reason);
        // ODL-14: only a full refund, of the whole payment.
        this.amount = payment.getAmount();
        this.status = Status.REQUESTED;
        this.requestedAt = Objects.requireNonNull(now);
        this.id = UUID.randomUUID();
    }

    /** The caller has revoked every permit that the payment still keeps in force (ODL-14). */
    public void approve(RoleAssignment administrator, Instant now) {
        var author = Staff.administrator(administrator, organization);
        if (status != Status.REQUESTED) throw new IllegalStateException("Odobrava se samo zatražen povrat. Osvježite pregled.");
        this.decidedBy = author;
        this.decidedAt = Objects.requireNonNull(now);
        this.status = Status.APPROVED;
    }

    public void reject(RoleAssignment administrator, String reason, Instant now) {
        var author = Staff.administrator(administrator, organization);
        if (status != Status.REQUESTED) throw new IllegalStateException("Odbija se samo zatražen povrat. Osvježite pregled.");
        this.rejectionReason = Staff.reason(reason);
        this.decidedBy = author;
        this.decidedAt = Objects.requireNonNull(now);
        this.status = Status.REJECTED;
    }

    /**
     * Records the payout of an approved refund, made no later than today and not before the money was collected. The
     * caller makes sure that the reference is not used by another payout.
     */
    public void execute(RoleAssignment administrator, Payment.Method method, LocalDate paidOn, String reference, Instant now, LocalDate today) {
        var author = Staff.administrator(administrator, organization);
        if (status != Status.APPROVED) throw new IllegalStateException("Isplata se evidentira za odobren povrat. Osvježite pregled.");
        if (method == null) throw new IllegalArgumentException("Izaberite način isplate.");
        if (paidOn == null) throw new IllegalArgumentException("Unesite datum isplate.");
        if (paidOn.isAfter(today)) throw new IllegalArgumentException("Datum isplate ne može biti u budućnosti.");
        if (paidOn.isBefore(payment.getCollectedOn())) throw new IllegalArgumentException("Datum isplate ne može biti prije datuma naplate.");
        this.reference = reference(reference);
        this.method = method;
        this.paidOn = paidOn;
        this.executedBy = author;
        this.executedAt = Objects.requireNonNull(now);
        this.status = Status.EXECUTED;
    }

    /** Blanks are collapsed, so the same voucher or reference typed twice is recognized as the same. */
    public static String reference(String text) {
        if (text == null || text.isBlank() || text.strip().length() > 100)
            throw new IllegalArgumentException("Unesite broj isplatnice ili referencu transakcije s izvoda, najviše 100 znakova.");
        return text.strip().replaceAll("\\s+", " ");
    }

    /** A requested, approved or executed refund holds the payment; a rejected one no longer does. */
    public boolean holdsPayment() { return status != Status.REJECTED; }

    public UUID getId() { return id; }
    public Long getVersion() { return version; }
    public Organization getOrganization() { return organization; }
    public Payment getPayment() { return payment; }
    public BigDecimal getAmount() { return amount; }
    public Status getStatus() { return status; }
    public String getReason() { return reason; }
    public RoleAssignment getRequestedBy() { return requestedBy; }
    public Instant getRequestedAt() { return requestedAt; }
    public RoleAssignment getDecidedBy() { return decidedBy; }
    public Instant getDecidedAt() { return decidedAt; }
    public String getRejectionReason() { return rejectionReason; }
    public Payment.Method getMethod() { return method; }
    public LocalDate getPaidOn() { return paidOn; }
    public String getReference() { return reference; }
    public RoleAssignment getExecutedBy() { return executedBy; }
    public Instant getExecutedAt() { return executedAt; }
}
