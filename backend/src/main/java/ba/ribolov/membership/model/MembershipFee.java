package ba.ribolov.membership.model;

import ba.ribolov.access.model.RoleAssignment;
import jakarta.persistence.*;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Objects;
import java.util.UUID;

/**
 * One version of a category's price list, in BAM. It applies to memberships that start on
 * {@code validFrom} or later, until the next version of the same category.
 */
@Entity
@Table(name = "membership_fee", schema = "membership",
        uniqueConstraints = @UniqueConstraint(name = "uq_fee_start", columnNames = {"category_id", "valid_from"}))
public class MembershipFee {
    @Id
    private UUID id;
    @Version
    private Long version;
    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "category_id", nullable = false, updatable = false, foreignKey = @ForeignKey(name = "fk_fee_category"))
    private MembershipCategory category;
    @Column(name = "valid_from", nullable = false, updatable = false)
    private LocalDate validFrom;
    @Column(nullable = false, precision = 10, scale = 2)
    private BigDecimal amount;
    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "created_by_id", nullable = false, updatable = false, foreignKey = @ForeignKey(name = "fk_fee_author"))
    private RoleAssignment createdBy;
    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    protected MembershipFee() {}

    public MembershipFee(MembershipCategory category, RoleAssignment administrator, LocalDate validFrom, String amount, Instant now) {
        this.category = Objects.requireNonNull(category);
        this.createdBy = Staff.administrator(administrator);
        if (!category.getOrganization().getId().equals(administrator.getOrganization().getId()))
            throw new IllegalArgumentException("Kategorija ne pripada udruženju.");
        if (category.isRetired()) throw new IllegalStateException("Povučena kategorija ne dobija nove cijene.");
        if (validFrom == null) throw new IllegalArgumentException("Unesite datum od kojeg cijena važi.");
        if (category.getFees().stream().anyMatch(fee -> fee.getValidFrom().equals(validFrom)))
            throw new IllegalStateException("Cijena s tim početkom važenja već postoji.");
        this.validFrom = validFrom;
        this.amount = parse(amount);
        this.createdAt = Objects.requireNonNull(now);
        this.id = UUID.randomUUID();
        category.addFee(this);
    }

    /**
     * Fixes a wrongly entered amount. The caller makes sure that no membership was requested under this price.
     *
     * @return the previous amount
     */
    public BigDecimal correct(String amount) {
        BigDecimal previous = this.amount, corrected = parse(amount);
        if (previous.compareTo(corrected) == 0) throw new IllegalArgumentException("Novi iznos je isti kao postojeći.");
        this.amount = corrected;
        return previous;
    }

    /** An exact amount with at most two decimals and a decimal point, never a floating-point number. */
    public static BigDecimal parse(String text) {
        if (text == null || !text.strip().matches("\\d{1,8}(\\.\\d{1,2})?"))
            throw new IllegalArgumentException("Iznos mora biti broj s najviše dvije decimale, na primjer 120.00.");
        var amount = new BigDecimal(text.strip()).setScale(2);
        if (amount.signum() <= 0) throw new IllegalArgumentException("Iznos mora biti veći od nule.");
        return amount;
    }

    public UUID getId() { return id; }
    public Long getVersion() { return version; }
    public MembershipCategory getCategory() { return category; }
    public LocalDate getValidFrom() { return validFrom; }
    public BigDecimal getAmount() { return amount; }
    public RoleAssignment getCreatedBy() { return createdBy; }
    public Instant getCreatedAt() { return createdAt; }
}