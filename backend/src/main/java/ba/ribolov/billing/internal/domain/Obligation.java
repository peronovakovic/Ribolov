package ba.ribolov.billing.internal.domain;

import ba.ribolov.access.model.RoleAssignment;
import ba.ribolov.membership.model.Membership;
import ba.ribolov.membership.model.MembershipStatus;
import ba.ribolov.organizations.model.Organization;
import jakarta.persistence.*;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Objects;
import java.util.UUID;

/**
 * The membership fee owed to an association for one approved membership, in BAM. The amount is the
 * price the membership was requested under and never changes. Whether it is settled follows from
 * the payments; the administrator may instead exempt the member or close the obligation, once.
 */
@Entity
@Table(name = "obligation", schema = "billing")
public class Obligation {
    public enum Outcome { EXEMPTED, CLOSED }
    /** UNSETTLED is owed, SETTLED is paid in full, EXEMPTED and CLOSED are decisions of the administrator. */
    public enum State { UNSETTLED, SETTLED, EXEMPTED, CLOSED }

    @Id
    private UUID id;
    @Version
    private Long version;
    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "organization_id", nullable = false, updatable = false, foreignKey = @ForeignKey(name = "fk_obligation_organization"))
    private Organization organization;
    @OneToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "membership_id", nullable = false, updatable = false, unique = true, foreignKey = @ForeignKey(name = "fk_obligation_membership"))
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
     * Opened when the request is approved. The fee is due on the first day of the period, or on the
     * day of approval when the membership is approved later.
     */
    public Obligation(Membership membership, Instant approvedAt, LocalDate approvalDay) {
        this.membership = Objects.requireNonNull(membership);
        if (membership.getStatus() != MembershipStatus.APPROVED) throw new IllegalStateException("Članarina se duguje za odobreno članstvo.");
        this.organization = membership.getOrganization();
        this.amount = membership.getFee().getAmount();
        this.createdAt = Objects.requireNonNull(approvedAt);
        this.dueDate = membership.getStartDate().isAfter(approvalDay) ? membership.getStartDate() : approvalDay;
        this.id = UUID.randomUUID();
    }

    /** Exempts the member from paying or closes the obligation. The caller makes sure that no payment settles it. */
    public void decide(Outcome outcome, RoleAssignment administrator, String reason, Instant now) {
        Objects.requireNonNull(outcome);
        var author = Staff.administrator(administrator, organization);
        if (this.outcome != null) throw new IllegalStateException("O ovoj obavezi je već odlučeno. Osvježite pregled.");
        if (outcome == Outcome.EXEMPTED && !membership.getCategory().isExemptionAllowed())
            throw new IllegalStateException("Kategorija ovog članstva ne dopušta oslobađanje od plaćanja.");
        this.decisionReason = Staff.reason(reason);
        this.outcome = outcome;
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
    public Organization getOrganization() { return organization; }
    public Membership getMembership() { return membership; }
    public BigDecimal getAmount() { return amount; }
    public Instant getCreatedAt() { return createdAt; }
    public LocalDate getDueDate() { return dueDate; }
    public Outcome getOutcome() { return outcome; }
    public Instant getDecidedAt() { return decidedAt; }
    public RoleAssignment getDecidedBy() { return decidedBy; }
    public String getDecisionReason() { return decisionReason; }
}
