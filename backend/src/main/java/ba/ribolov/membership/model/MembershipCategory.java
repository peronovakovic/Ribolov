package ba.ribolov.membership.model;

import ba.ribolov.access.model.RoleAssignment;
import ba.ribolov.organizations.model.Organization;
import jakarta.persistence.*;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/** A kind of membership that an association offers, with its own dated price list. */
@Entity
@Table(name = "membership_category", schema = "membership")
public class MembershipCategory {
    @Id
    private UUID id;
    @Version
    private Long version;
    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "organization_id", nullable = false, updatable = false, foreignKey = @ForeignKey(name = "fk_category_organization"))
    private Organization organization;
    @Column(nullable = false, length = 100, updatable = false)
    private String name;
    @Column(name = "retired_at")
    private Instant retiredAt;
    // Marked in advance: only members of such a category may be exempted from paying the fee.
    @Column(name = "exemption_allowed", nullable = false)
    private boolean exemptionAllowed;
    // "Redovni član": every association has it from its start and never retires it. Only the database makes one.
    @Column(nullable = false, updatable = false)
    private boolean regular;
    @OneToMany(mappedBy = "category", fetch = FetchType.LAZY)
    @OrderBy("validFrom")
    private List<MembershipFee> fees = new ArrayList<>();

    protected MembershipCategory() {}

    public MembershipCategory(RoleAssignment administrator, String name) { this(administrator, name, false); }

    public MembershipCategory(RoleAssignment administrator, String name, boolean exemptionAllowed) {
        this.organization = Staff.administrator(administrator).getOrganization();
        if (name == null || name.isBlank() || name.strip().length() > 100)
            throw new IllegalArgumentException("Naziv kategorije mora imati od 1 do 100 znakova.");
        this.name = name.strip().replaceAll("\\s+", " ");
        this.exemptionAllowed = exemptionAllowed;
        this.id = UUID.randomUUID();
    }

    /** A retired category takes no new requests or prices; memberships that use it keep it. */
    public void retire(Instant now) {
        if (regular) throw new IllegalStateException("Kategorija „" + name + "” postoji u svakom udruženju i ne povlači se.");
        if (retiredAt != null) throw new IllegalStateException("Kategorija je već povučena.");
        retiredAt = Objects.requireNonNull(now);
    }

    /** Applies to later exemptions only; an exemption already granted stays. */
    public void allowExemption(boolean allowed) {
        if (retiredAt != null) throw new IllegalStateException("Povučena kategorija se ne mijenja.");
        if (exemptionAllowed == allowed) throw new IllegalStateException(allowed
                ? "Kategorija već dopušta oslobađanje od plaćanja." : "Kategorija već ne dopušta oslobađanje od plaćanja.");
        exemptionAllowed = allowed;
    }

    /** The price list version for a membership that starts on the given day: the latest one in force by then. */
    public Optional<MembershipFee> feeOn(LocalDate start) {
        return fees.stream().filter(fee -> !fee.getValidFrom().isAfter(start)).max(Comparator.comparing(MembershipFee::getValidFrom));
    }

    /**
     * The price list version for a membership of the period [start, end): the one in force on the first day, or, when
     * the category had no price yet, the first one introduced during the period.
     */
    public Optional<MembershipFee> feeFor(LocalDate start, LocalDate end) {
        return feeOn(start).or(() -> fees.stream().filter(fee -> fee.getValidFrom().isBefore(end))
                .min(Comparator.comparing(MembershipFee::getValidFrom)));
    }

    void addFee(MembershipFee fee) { fees.add(fee); }

    public UUID getId() { return id; }
    public Long getVersion() { return version; }
    public Organization getOrganization() { return organization; }
    public String getName() { return name; }
    public Instant getRetiredAt() { return retiredAt; }
    public boolean isRetired() { return retiredAt != null; }
    public boolean isExemptionAllowed() { return exemptionAllowed; }
    public boolean isRegular() { return regular; }
    public List<MembershipFee> getFees() { return Collections.unmodifiableList(fees); }
}