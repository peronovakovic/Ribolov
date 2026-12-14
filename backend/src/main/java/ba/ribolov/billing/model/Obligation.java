package ba.ribolov.billing.model;

import ba.ribolov.access.model.RoleAssignment;
import ba.ribolov.membership.model.Membership;
import ba.ribolov.membership.model.MembershipStatus;
import ba.ribolov.organizations.model.Organization;
import ba.ribolov.people.model.Person;
import jakarta.persistence.*;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Objects;
import java.util.UUID;

/**
 * What a person owes an association for one approved membership or one approved permit request, in BAM (UPL-01).
 * The amount never changes. Whether it is settled follows from the payments; the administrator may instead
 * exempt a member or close a membership fee, and a permit obligation is closed when its request is cancelled or the
 * full refund of its payment is executed.
 * A free permit is exempted from the start, on the basis its product states.
 */
@Entity
@Table(name = "obligation", schema = "billing")
public class Obligation {
    public enum Kind { MEMBERSHIP_FEE, PERMIT }
    public enum Outcome { EXEMPTED, CLOSED }
    /** UNSETTLED is owed, SETTLED is paid in full, EXEMPTED and CLOSED are decisions. */
    public enum State { UNSETTLED, SETTLED, EXEMPTED, CLOSED }

    @Id
    private UUID id;
    @Version
    private Long version;
    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20, updatable = false)
    private Kind kind;
    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "organization_id", nullable = false, updatable = false, foreignKey = @ForeignKey(name = "fk_obligation_organization"))
    private Organization organization;
    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "person_id", nullable = false, updatable = false, foreignKey = @ForeignKey(name = "fk_obligation_person"))
    private Person person;
    /** Set for a membership fee only. */
    @OneToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "membership_id", updatable = false, unique = true, foreignKey = @ForeignKey(name = "fk_obligation_membership"))
    private Membership membership;
    @Column(nullable = false, precision = 10, scale = 2, updatable = false)
    private BigDecimal amount;
    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;
    @Column(name = "due_date", nullable = false, updatable = false)
    private LocalDate dueDate;
    @Enumerated(EnumType.STRING)
    @Column(length = 20)
    private Outcome outcome;
    @Column(name = "decided_at")
    private Instant decidedAt;
    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "decided_by_id", foreignKey = @ForeignKey(name = "fk_obligation_decision_author"))
    private RoleAssignment decidedBy;
    @Column(name = "decision_reason", length = 1000)
    private String decisionReason;

    protected Obligation() {}

    /**
     * The membership fee, opened when the request is approved. It is due on the first day of the period, or on the
     * day of approval when the membership is approved later.
     */
    public Obligation(Membership membership, Instant approvedAt, LocalDate approvalDay) {
        this.membership = Objects.requireNonNull(membership);
        if (membership.getStatus() != MembershipStatus.APPROVED) throw new IllegalStateException("Članarina se duguje za odobreno članstvo.");
        this.kind = Kind.MEMBERSHIP_FEE;
        this.organization = membership.getOrganization();
        this.person = membership.getPerson();
        this.amount = membership.getFee().getAmount();
        this.createdAt = Objects.requireNonNull(approvedAt);
        this.dueDate = membership.getStartDate().isAfter(approvalDay) ? membership.getStartDate() : approvalDay;
        this.id = UUID.randomUUID();
    }

    /**
     * The price of an approved permit request, owed to the association of the staff member who approves it. A price
     * of zero is exempted at once on the {@code exemptionBasis} that the administrator published with the product.
     */
    public Obligation(RoleAssignment approver, Person person, BigDecimal amount, String exemptionBasis, Instant now, LocalDate dueDate) {
        this.organization = Objects.requireNonNull(approver.getOrganization(), "organization");
        Staff.member(approver, organization);
        this.kind = Kind.PERMIT;
        this.person = Objects.requireNonNull(person);
        this.amount = Objects.requireNonNull(amount).setScale(2);
        if (this.amount.signum() < 0) throw new IllegalArgumentException("Iznos ne može biti negativan.");
        this.createdAt = Objects.requireNonNull(now);
        this.dueDate = Objects.requireNonNull(dueDate);
        if (this.amount.signum() == 0) {
            if (exemptionBasis == null || exemptionBasis.isBlank())
                throw new IllegalArgumentException("Besplatna dozvola traži osnovu oslobađanja.");
            this.outcome = Outcome.EXEMPTED;
            this.decidedBy = approver;
            this.decidedAt = now;
            this.decisionReason = Staff.reason(exemptionBasis);
        }
        this.id = UUID.randomUUID();
    }

    /** Exempts the member from paying or closes the fee. The caller makes sure that no payment settles it. */
    public void decide(Outcome outcome, RoleAssignment administrator, String reason, Instant now) {
        Objects.requireNonNull(outcome);
        if (kind != Kind.MEMBERSHIP_FEE) throw new IllegalStateException("O obavezi za dozvolu se odlučuje kroz zahtjev za dozvolu.");
        var author = Staff.administrator(administrator, organization);
        if (this.outcome != null) throw new IllegalStateException("O ovoj obavezi je već odlučeno. Osvježite pregled.");
        if (outcome == Outcome.EXEMPTED && !membership.getCategory().isExemptionAllowed())
            throw new IllegalStateException("Kategorija ovog članstva ne dopušta oslobađanje od plaćanja.");
        this.decisionReason = Staff.reason(reason);
        this.outcome = outcome;
        this.decidedBy = author;
        this.decidedAt = Objects.requireNonNull(now);
    }

    /** Closes a permit obligation whose request was cancelled. The caller makes sure that no payment settles it. */
    public void closeForCancelledRequest(RoleAssignment staff, String reason, Instant now) {
        if (kind != Kind.PERMIT) throw new IllegalStateException("Zatvara se samo obaveza za dozvolu.");
        var author = Staff.member(staff, organization);
        if (this.outcome != null) throw new IllegalStateException("O ovoj obavezi je već odlučeno. Osvježite pregled.");
        this.decisionReason = Staff.reason(reason);
        this.outcome = Outcome.CLOSED;
        this.decidedBy = author;
        this.decidedAt = Objects.requireNonNull(now);
    }

    /**
     * UPL-07: the administrator closes a permit obligation once the full refund of its payment is executed, so that it
     * is not owed again. The caller makes sure that the refund is executed.
     */
    public void closeForRefund(RoleAssignment administrator, String reason, Instant now) {
        if (kind != Kind.PERMIT) throw new IllegalStateException("Povratom se zatvara samo obaveza za dozvolu.");
        var author = Staff.administrator(administrator, organization);
        if (this.outcome != null) throw new IllegalStateException("O ovoj obavezi je već odlučeno. Osvježite pregled.");
        this.decisionReason = Staff.reason(reason);
        this.outcome = Outcome.CLOSED;
        this.decidedBy = author;
        this.decidedAt = Objects.requireNonNull(now);
    }

    public State state(boolean paid) {
        if (outcome == Outcome.EXEMPTED) return State.EXEMPTED;
        if (outcome == Outcome.CLOSED) return State.CLOSED;
        return paid ? State.SETTLED : State.UNSETTLED;
    }

    public UUID getId() { return id; }
    public Long getVersion() { return version; }
    public Kind getKind() { return kind; }
    public Organization getOrganization() { return organization; }
    public Person getPerson() { return person; }
    public Membership getMembership() { return membership; }
    public BigDecimal getAmount() { return amount; }
    public Instant getCreatedAt() { return createdAt; }
    public LocalDate getDueDate() { return dueDate; }
    public Outcome getOutcome() { return outcome; }
    public Instant getDecidedAt() { return decidedAt; }
    public RoleAssignment getDecidedBy() { return decidedBy; }
    public String getDecisionReason() { return decisionReason; }
}
