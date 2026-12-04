package ba.ribolov.people.internal.domain;

import ba.ribolov.access.model.RoleAssignment;
import ba.ribolov.organizations.model.Organization;
import ba.ribolov.people.model.IdentityVerification;
import ba.ribolov.people.model.Person;
import jakarta.persistence.*;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Objects;
import java.util.UUID;

/** Insert-only business audit of changes to a person, kept in the scope of the acting association. */
@Entity
@Table(name = "person_event", schema = "people")
public class PersonEvent {
    public enum Action { PERSON_REGISTERED, PERSON_UPDATED, IDENTITY_VERIFIED }

    @Id
    private UUID id;
    @Column(name = "occurred_at", nullable = false, updatable = false)
    private Instant occurredAt;
    // The acting assignment carries the user, the active role and the association.
    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "actor_id", nullable = false, updatable = false, foreignKey = @ForeignKey(name = "fk_person_event_actor"))
    private RoleAssignment actor;
    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "organization_id", nullable = false, updatable = false, foreignKey = @ForeignKey(name = "fk_person_event_organization"))
    private Organization organization;
    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "person_id", nullable = false, updatable = false, foreignKey = @ForeignKey(name = "fk_person_event_person"))
    private Person person;
    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "verification_id", updatable = false, foreignKey = @ForeignKey(name = "fk_person_event_verification"))
    private IdentityVerification verification;
    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 40, updatable = false)
    private Action action;
    @Column(length = 1000, updatable = false)
    private String reason;
    @Column(name = "previous_first_name", length = 100, updatable = false)
    private String previousFirstName;
    @Column(name = "previous_last_name", length = 100, updatable = false)
    private String previousLastName;
    @Column(name = "previous_birth_date", updatable = false)
    private LocalDate previousBirthDate;

    protected PersonEvent() {}

    private PersonEvent(RoleAssignment actor, Person person, Action action, String reason, Instant now) {
        this.actor = Objects.requireNonNull(actor);
        this.organization = Objects.requireNonNull(actor.getOrganization());
        this.person = Objects.requireNonNull(person);
        this.action = action;
        this.occurredAt = Objects.requireNonNull(now);
        this.reason = reason == null || reason.isBlank() ? null : reason.strip();
        if (this.reason != null && this.reason.length() > 1000)
            throw new IllegalArgumentException("Razlog može imati najviše 1000 znakova.");
        this.id = UUID.randomUUID();
    }

    public static PersonEvent registered(RoleAssignment actor, Person person, Instant now) {
        return new PersonEvent(actor, person, Action.PERSON_REGISTERED, null, now);
    }

    /** A change always states its reason; the previous identity data is kept when it was replaced. */
    public static PersonEvent updated(RoleAssignment actor, Person person, String reason, String previousFirstName,
            String previousLastName, LocalDate previousBirthDate, Instant now) {
        if (reason == null || reason.isBlank()) throw new IllegalArgumentException("Unesite razlog promjene, najviše 1000 znakova.");
        var event = new PersonEvent(actor, person, Action.PERSON_UPDATED, reason, now);
        event.previousFirstName = previousFirstName;
        event.previousLastName = previousLastName;
        event.previousBirthDate = previousBirthDate;
        return event;
    }

    public static PersonEvent verified(RoleAssignment actor, IdentityVerification verification, Instant now) {
        var event = new PersonEvent(actor, verification.getPerson(), Action.IDENTITY_VERIFIED, null, now);
        event.verification = verification;
        return event;
    }

    public UUID getId() { return id; }
    public Instant getOccurredAt() { return occurredAt; }
    public RoleAssignment getActor() { return actor; }
    public Organization getOrganization() { return organization; }
    public Person getPerson() { return person; }
    public IdentityVerification getVerification() { return verification; }
    public Action getAction() { return action; }
    public String getReason() { return reason; }
    public String getPreviousFirstName() { return previousFirstName; }
    public String getPreviousLastName() { return previousLastName; }
    public LocalDate getPreviousBirthDate() { return previousBirthDate; }
}
