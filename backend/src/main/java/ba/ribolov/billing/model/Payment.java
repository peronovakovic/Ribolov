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
 * Money that staff actually received for an obligation: cash with a receipt or a bank transfer seen
 * on the statement. A recorded payment never changes; a wrongly entered one is reversed by the
 * administrator with a reason, and the reversal is kept with it.
 */
@Entity
@Table(name = "payment", schema = "billing",
        uniqueConstraints = @UniqueConstraint(name = "uq_payment_operation", columnNames = {"organization_id", "operation_key"}))
public class Payment {
    public enum Method { CASH, BANK_TRANSFER }

    @Id
    private UUID id;
    @Version
    private Long version;
    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "organization_id", nullable = false, updatable = false, foreignKey = @ForeignKey(name = "fk_payment_organization"))
    private Organization organization;
    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "obligation_id", nullable = false, updatable = false, foreignKey = @ForeignKey(name = "fk_payment_obligation"))
    private Obligation obligation;
    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20, updatable = false)
    private Method method;
    @Column(nullable = false, precision = 10, scale = 2, updatable = false)
    private BigDecimal amount;
    @Column(name = "collected_on", nullable = false, updatable = false)
    private LocalDate collectedOn;
    // The cash receipt number or the bank transaction reference from the statement.
    @Column(nullable = false, length = 100, updatable = false)
    private String reference;
    @Column(length = 1000, updatable = false)
    private String note;
    // Chosen by the client for one submission; repeating it returns this payment instead of a second one.
    @Column(name = "operation_key", nullable = false, updatable = false)
    private UUID operationKey;
    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "recorded_by_id", nullable = false, updatable = false, foreignKey = @ForeignKey(name = "fk_payment_author"))
    private RoleAssignment recordedBy;
    @Column(name = "recorded_at", nullable = false, updatable = false)
    private Instant recordedAt;
    @Column(name = "reversed_at")
    private Instant reversedAt;
    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "reversed_by_id", foreignKey = @ForeignKey(name = "fk_payment_reversal_author"))
    private RoleAssignment reversedBy;
    @Column(name = "reversal_reason", length = 1000)
    private String reversalReason;

    protected Payment() {}

    /**
     * One full payment of the obligation. The caller makes sure that nothing settles or decides the
     * obligation yet and that the reference is not used by another payment.
     */
    public Payment(Obligation obligation, RoleAssignment staff, UUID operationKey, Method method, String amount,
            LocalDate collectedOn, String reference, String note, Instant now, LocalDate today) {
        this.obligation = Objects.requireNonNull(obligation);
        this.organization = obligation.getOrganization();
        this.recordedBy = Staff.member(staff, organization);
        this.operationKey = Objects.requireNonNull(operationKey);
        if (method == null) throw new IllegalArgumentException("Izaberite način plaćanja.");
        this.method = method;
        this.amount = parse(amount);
        if (this.amount.compareTo(obligation.getAmount()) != 0) throw new IllegalArgumentException("Iznos uplate mora biti jednak iznosu " + (obligation.getKind() == Obligation.Kind.PERMIT ? "dozvole" : "članarine") + " ("
                + obligation.getAmount().toPlainString().replace('.', ',') + " KM). Djelimične i neraspoređene uplate se još ne evidentiraju.");
        if (collectedOn == null) throw new IllegalArgumentException("Unesite datum naplate.");
        if (collectedOn.isAfter(today)) throw new IllegalArgumentException("Datum naplate ne može biti u budućnosti.");
        this.collectedOn = collectedOn;
        this.reference = reference(reference);
        this.note = note(note);
        this.recordedAt = Objects.requireNonNull(now);
        this.id = UUID.randomUUID();
    }

    /** Whether a repeated submission with the same operation key carries the same payment. */
    public boolean sameAs(Obligation obligation, Method method, String amount, LocalDate collectedOn, String reference, String note) {
        try {
            return this.obligation.getId().equals(obligation.getId()) && this.method == method && this.amount.compareTo(parse(amount)) == 0
                    && this.collectedOn.equals(collectedOn) && this.reference.equals(reference(reference)) && Objects.equals(this.note, note(note));
        } catch (IllegalArgumentException different) {
            return false;
        }
    }

    /** Reverses a wrongly entered payment; the obligation is unsettled again unless decided otherwise. */
    public void reverse(RoleAssignment administrator, String reason, Instant now) {
        var author = Staff.administrator(administrator, organization);
        if (reversedAt != null) throw new IllegalStateException("Uplata je već stornirana. Osvježite pregled.");
        this.reversalReason = Staff.reason(reason);
        this.reversedBy = author;
        this.reversedAt = Objects.requireNonNull(now);
    }

    /** An exact amount with at most two decimals and a decimal point, never a floating-point number. */
    public static BigDecimal parse(String text) {
        if (text == null || !text.strip().matches("\\d{1,8}(\\.\\d{1,2})?"))
            throw new IllegalArgumentException("Iznos mora biti broj s najviše dvije decimale, na primjer 120.00.");
        var amount = new BigDecimal(text.strip()).setScale(2);
        if (amount.signum() <= 0) throw new IllegalArgumentException("Iznos mora biti veći od nule.");
        return amount;
    }

    /** Blanks are collapsed, so the same receipt or reference typed twice is recognized as the same. */
    public static String reference(String text) {
        if (text == null || text.isBlank() || text.strip().length() > 100)
            throw new IllegalArgumentException("Unesite broj blagajničke potvrde ili referencu transakcije s izvoda, najviše 100 znakova.");
        return text.strip().replaceAll("\\s+", " ");
    }

    private static String note(String text) {
        var value = text == null || text.isBlank() ? null : text.strip();
        if (value != null && value.length() > 1000) throw new IllegalArgumentException("Napomena može imati najviše 1000 znakova.");
        return value;
    }

    public UUID getId() { return id; }
    public Long getVersion() { return version; }
    public Organization getOrganization() { return organization; }
    public Obligation getObligation() { return obligation; }
    public Method getMethod() { return method; }
    public BigDecimal getAmount() { return amount; }
    public LocalDate getCollectedOn() { return collectedOn; }
    public String getReference() { return reference; }
    public String getNote() { return note; }
    public UUID getOperationKey() { return operationKey; }
    public RoleAssignment getRecordedBy() { return recordedBy; }
    public Instant getRecordedAt() { return recordedAt; }
    public Instant getReversedAt() { return reversedAt; }
    public RoleAssignment getReversedBy() { return reversedBy; }
    public String getReversalReason() { return reversalReason; }
    public boolean isReversed() { return reversedAt != null; }
}
