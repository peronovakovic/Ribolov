package ba.ribolov.membership.internal.domain;

import ba.ribolov.access.model.RoleAssignment;
import ba.ribolov.membership.model.Membership;
import ba.ribolov.membership.model.MembershipCategory;
import ba.ribolov.membership.model.MembershipFee;
import ba.ribolov.membership.model.MembershipStatus;
import ba.ribolov.organizations.model.Organization;
import jakarta.persistence.*;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/** Insert-only history of the price list and of every status change of a membership. */
@Entity
@Table(name = "membership_event", schema = "membership")
public class MembershipEvent {
    public enum Action { CATEGORY_CREATED, CATEGORY_RETIRED, EXEMPTION_ALLOWED, EXEMPTION_WITHDRAWN, FEE_SET, FEE_CORRECTED,
        MEMBERSHIP_REQUESTED, MEMBERSHIP_STATUS_CHANGED }

    @Id
    private UUID id;
    @Column(name = "occurred_at", nullable = false, updatable = false)
    private Instant occurredAt;
    // The acting assignment carries the user and the role that was active at the time.
    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "actor_id", nullable = false, updatable = false, foreignKey = @ForeignKey(name = "fk_membership_event_actor"))
    private RoleAssignment actor;
    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "organization_id", nullable = false, updatable = false, foreignKey = @ForeignKey(name = "fk_membership_event_organization"))
    private Organization organization;
    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "membership_id", updatable = false, foreignKey = @ForeignKey(name = "fk_membership_event_membership"))
    private Membership membership;
    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "category_id", updatable = false, foreignKey = @ForeignKey(name = "fk_membership_event_category"))
    private MembershipCategory category;
    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "fee_id", updatable = false, foreignKey = @ForeignKey(name = "fk_membership_event_fee"))
    private MembershipFee fee;
    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 40, updatable = false)
    private Action action;
    @Enumerated(EnumType.STRING)
    @Column(name = "previous_status", length = 20, updatable = false)
    private MembershipStatus previousStatus;
    @Enumerated(EnumType.STRING)
    @Column(name = "new_status", length = 20, updatable = false)
    private MembershipStatus newStatus;
    @Column(name = "previous_amount", precision = 10, scale = 2, updatable = false)
    private BigDecimal previousAmount;
    @Column(length = 1000, updatable = false)
    private String reason;

    protected MembershipEvent() {}

    private MembershipEvent(RoleAssignment actor, Action action, String reason, Instant now) {
        this(actor, actor.getOrganization(), action, reason, now);
    }

    private MembershipEvent(RoleAssignment actor, Organization organization, Action action, String reason, Instant now) {
        this.actor = Objects.requireNonNull(actor);
        this.organization = Objects.requireNonNull(organization);
        this.action = action;
        this.occurredAt = Objects.requireNonNull(now);
        this.reason = reason == null || reason.isBlank() ? null : reason.strip();
        if (this.reason != null && this.reason.length() > 1000)
            throw new IllegalArgumentException("Razlog može imati najviše 1000 znakova.");
        this.id = UUID.randomUUID();
    }

    public static MembershipEvent categoryCreated(RoleAssignment actor, MembershipCategory category, Instant now) {
        var event = new MembershipEvent(actor, Action.CATEGORY_CREATED, null, now);
        event.category = category;
        return event;
    }

    public static MembershipEvent categoryRetired(RoleAssignment actor, MembershipCategory category, Instant now) {
        var event = new MembershipEvent(actor, Action.CATEGORY_RETIRED, null, now);
        event.category = category;
        return event;
    }

    public static MembershipEvent exemptionChanged(RoleAssignment actor, MembershipCategory category, Instant now) {
        var event = new MembershipEvent(actor, category.isExemptionAllowed() ? Action.EXEMPTION_ALLOWED : Action.EXEMPTION_WITHDRAWN, null, now);
        event.category = category;
        return event;
    }

    public static MembershipEvent feeSet(RoleAssignment actor, MembershipFee fee, Instant now) {
        var event = new MembershipEvent(actor, Action.FEE_SET, null, now);
        event.category = fee.getCategory();
        event.fee = fee;
        return event;
    }

    public static MembershipEvent feeCorrected(RoleAssignment actor, MembershipFee fee, BigDecimal previousAmount, String reason, Instant now) {
        if (reason == null || reason.isBlank()) throw new IllegalArgumentException("Unesite razlog, najviše 1000 znakova.");
        var event = new MembershipEvent(actor, Action.FEE_CORRECTED, reason, now);
        event.category = fee.getCategory();
        event.fee = fee;
        event.previousAmount = Objects.requireNonNull(previousAmount);
        return event;
    }

    public static MembershipEvent requested(RoleAssignment actor, Membership membership, Instant now) {
        var event = new MembershipEvent(actor, membership.getOrganization(), Action.MEMBERSHIP_REQUESTED, null, now);
        event.membership = membership;
        event.newStatus = membership.getStatus();
        return event;
    }

    /** Keeps the previous and the new status, the author, the time and the reason of the change. */
    public static MembershipEvent statusChanged(RoleAssignment actor, Membership membership, MembershipStatus previous, String reason, Instant now) {
        var event = new MembershipEvent(actor, membership.getOrganization(), Action.MEMBERSHIP_STATUS_CHANGED, reason, now);
        event.membership = membership;
        event.previousStatus = Objects.requireNonNull(previous);
        event.newStatus = membership.getStatus();
        return event;
    }

    public UUID getId() { return id; }
    public Instant getOccurredAt() { return occurredAt; }
    public RoleAssignment getActor() { return actor; }
    public Organization getOrganization() { return organization; }
    public Membership getMembership() { return membership; }
    public MembershipCategory getCategory() { return category; }
    public MembershipFee getFee() { return fee; }
    public Action getAction() { return action; }
    public MembershipStatus getPreviousStatus() { return previousStatus; }
    public MembershipStatus getNewStatus() { return newStatus; }
    public BigDecimal getPreviousAmount() { return previousAmount; }
    public String getReason() { return reason; }
}
