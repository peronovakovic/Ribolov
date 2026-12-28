package ba.ribolov.membership.model;

import ba.ribolov.access.api.Role;
import ba.ribolov.access.model.RoleAssignment;
import ba.ribolov.organizations.model.Organization;
import ba.ribolov.people.model.Person;
import jakarta.persistence.*;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Objects;
import java.util.UUID;

/**
 * The relation of a person and one association for a period and a category. A new season is a
 * new membership; an earlier one is never rewritten.
 */
@Entity
@Table(name = "membership", schema = "membership")
public class Membership {
    @Id
    private UUID id;
    @Version
    private Long version;
    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "person_id", nullable = false, updatable = false, foreignKey = @ForeignKey(name = "fk_membership_person"))
    private Person person;
    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "organization_id", nullable = false, updatable = false, foreignKey = @ForeignKey(name = "fk_membership_organization"))
    private Organization organization;
    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "category_id", nullable = false, updatable = false, foreignKey = @ForeignKey(name = "fk_membership_category"))
    private MembershipCategory category;
    // The price list version the request was made under; a later price change does not touch it.
    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "fee_id", nullable = false, updatable = false, foreignKey = @ForeignKey(name = "fk_membership_fee"))
    private MembershipFee fee;
    // The period is [startDate, endDate): the end date is the first day that is not covered.
    @Column(name = "start_date", nullable = false, updatable = false)
    private LocalDate startDate;
    @Column(name = "end_date", nullable = false, updatable = false)
    private LocalDate endDate;
    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    private MembershipStatus status;
    @Column(length = 1000, updatable = false)
    private String note;
    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "requested_by_id", nullable = false, updatable = false, foreignKey = @ForeignKey(name = "fk_membership_author"))
    private RoleAssignment requestedBy;
    @Column(name = "requested_at", nullable = false, updatable = false)
    private Instant requestedAt;
    /** Initial approval or rejection. A reinstatement does not change the admission decision. */
    @Column(name = "decided_at")
    private Instant decidedAt;
    @Column(name = "from_portal", nullable = false, updatable = false)
    private boolean fromPortal;
    // Identification numbers of the member, kept by the association with the membership and not with the person.
    @Column(name = "national_id", length = 13, updatable = false)
    private String nationalId;
    @Column(name = "identity_card_number", length = 30, updatable = false)
    private String identityCardNumber;

    protected Membership() {}

    /** A request that also records the member's JMBG and identity card number; either may be absent. */
    public Membership(Person person, RoleAssignment staff, MembershipCategory category, LocalDate startDate, LocalDate endDate,
            String note, String nationalId, String identityCardNumber, Instant now) {
        this(person, staff, category, startDate, endDate, note, now);
        this.nationalId = MemberNumbers.nationalId(nationalId, person.getBirthDate());
        this.identityCardNumber = MemberNumbers.identityCard(identityCardNumber);
    }

    /** A request; the caller makes sure that the association keeps the person. */
    public Membership(Person person, RoleAssignment staff, MembershipCategory category, LocalDate startDate, LocalDate endDate,
            String note, Instant now) {
        this(person, Staff.member(staff), category, startDate, endDate, note, now, false);
    }

    public static Membership requestedByAngler(Person person, RoleAssignment angler, MembershipCategory category,
                                                int year, String note, Instant now) {
        if (angler.getRole() != Role.ANGLER || angler.getOrganization() != null || !category.getOrganization().isActive())
            throw new IllegalArgumentException("Zahtjev šalje ribolovac aktivnom udruženju.");
        var start = LocalDate.of(year, 1, 1);
        return new Membership(person, angler, category, start, start.plusYears(1), note, now, true);
    }

    private Membership(Person person, RoleAssignment author, MembershipCategory category, LocalDate startDate, LocalDate endDate,
                       String note, Instant now, boolean fromPortal) {
        this.person = Objects.requireNonNull(person);
        this.requestedBy = author;
        this.fromPortal = fromPortal;
        this.organization = fromPortal ? category.getOrganization() : author.getOrganization();
        this.category = Objects.requireNonNull(category);
        if (!category.getOrganization().getId().equals(organization.getId()))
            throw new IllegalArgumentException("Kategorija ne pripada udruženju.");
        if (category.isRetired()) throw new IllegalStateException("Kategorija je povučena i ne prima nove zahtjeve.");
        if (startDate == null || endDate == null) throw new IllegalArgumentException("Unesite početak i kraj perioda.");
        if (!endDate.isAfter(startDate)) throw new IllegalArgumentException("Kraj perioda mora biti poslije početka.");
        this.startDate = startDate;
        this.endDate = endDate;
        this.fee = category.feeFor(startDate, endDate)
                .orElseThrow(() -> new IllegalStateException("Kategorija nema cijenu koja važi u tom periodu."));
        this.note = note == null || note.isBlank() ? null : note.strip();
        if (this.note != null && this.note.length() > 1000) throw new IllegalArgumentException("Napomena može imati najviše 1000 znakova.");
        this.requestedAt = Objects.requireNonNull(now);
        this.status = MembershipStatus.REQUESTED;
        this.id = UUID.randomUUID();
    }

    /**
     * A request is approved, rejected or cancelled; an approved membership is suspended or terminated;
     * a suspended one is restored or terminated. A closed record is never reopened.
     */
    public boolean allows(MembershipStatus target) {
        return switch (status) {
            case REQUESTED -> target == MembershipStatus.APPROVED || target == MembershipStatus.REJECTED || target == MembershipStatus.CANCELLED;
            case APPROVED -> target == MembershipStatus.SUSPENDED || target == MembershipStatus.TERMINATED;
            case SUSPENDED -> target == MembershipStatus.APPROVED || target == MembershipStatus.TERMINATED;
            default -> false;
        };
    }

    /** @return the previous status */
    public MembershipStatus change(MembershipStatus target, Instant now) {
        if (!allows(target)) throw new IllegalStateException("Ova promjena stanja nije moguća. Osvježite pregled članstva.");
        var previous = status;
        if (previous == MembershipStatus.REQUESTED && target != MembershipStatus.CANCELLED)
            decidedAt = Objects.requireNonNull(now);
        status = target;
        return previous;
    }

    /** Approved and suspended memberships of one person in one association may not share a day. */
    public boolean occupies(LocalDate start, LocalDate end) {
        return (status == MembershipStatus.APPROVED || status == MembershipStatus.SUSPENDED)
                && startDate.isBefore(end) && start.isBefore(endDate);
    }

    public UUID getId() { return id; }
    public boolean hasBeenApproved() {
        return status == MembershipStatus.APPROVED || status == MembershipStatus.SUSPENDED || status == MembershipStatus.TERMINATED;
    }
    public Long getVersion() { return version; }
    public Person getPerson() { return person; }
    public Organization getOrganization() { return organization; }
    public MembershipCategory getCategory() { return category; }
    public MembershipFee getFee() { return fee; }
    public LocalDate getStartDate() { return startDate; }
    public LocalDate getEndDate() { return endDate; }
    public MembershipStatus getStatus() { return status; }
    public String getNote() { return note; }
    public RoleAssignment getRequestedBy() { return requestedBy; }
    public Instant getRequestedAt() { return requestedAt; }
    public boolean isFromPortal() { return fromPortal; }
    public String getNationalId() { return nationalId; }
    public String getIdentityCardNumber() { return identityCardNumber; }
}
