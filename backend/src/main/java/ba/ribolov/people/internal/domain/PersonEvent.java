package ba.ribolov.people.internal.domain;

import ba.ribolov.access.model.RoleAssignment;
import ba.ribolov.organizations.model.Organization;
import ba.ribolov.people.model.IdentityVerification;
import ba.ribolov.people.model.Person;
import ba.ribolov.people.model.PersonAccount;
import ba.ribolov.people.model.PersonRegistration;
import jakarta.persistence.*;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Objects;
import java.util.UUID;

/** Insert-only business audit of changes to a person, kept in the scope of the acting association. */
@Entity
@Table(name = "person_event", schema = "people")
public class PersonEvent {
    public enum Action { PERSON_REGISTERED, PERSON_UPDATED, IDENTITY_VERIFIED,
        ACCOUNT_INVITED, ACCOUNT_INVITATION_REVOKED, ACCOUNT_LINKED, ACCOUNT_UNLINKED, SELF_REGISTERED }

    @Id
    private UUID id;
    @Column(name = "occurred_at", nullable = false, updatable = false)
    private Instant occurredAt;
    // The acting assignment carries the user and the active role. Staff act within their own
    // association; a person who connects their account acts within the association that invited them.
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
    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "account_invitation_id", updatable = false, foreignKey = @ForeignKey(name = "fk_person_event_invitation"))
    private AccountInvitation accountInvitation;
    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "person_account_id", updatable = false, foreignKey = @ForeignKey(name = "fk_person_event_account"))
    private PersonAccount personAccount;

    protected PersonEvent() {}

    private PersonEvent(RoleAssignment actor, Person person, Action action, String reason, Instant now) {
        this(actor, actor.getOrganization(), person, action, reason, now);
    }

    private PersonEvent(RoleAssignment actor, Organization organization, Person person, Action action, String reason, Instant now) {
        this.actor = Objects.requireNonNull(actor);
        this.organization = Objects.requireNonNull(organization);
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

    /** The actor is the person's own angler assignment; the event stays in the scope of the association they turned to. */
    public static PersonEvent selfRegistered(PersonRegistration registration) {
        return new PersonEvent(registration.getRegisteredBy(), registration.getOrganization(), registration.getPerson(), Action.SELF_REGISTERED,
                null, registration.getRegisteredAt());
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

    public static PersonEvent invited(RoleAssignment actor, AccountInvitation invitation, Instant now) {
        var event = new PersonEvent(actor, invitation.getPerson(), Action.ACCOUNT_INVITED, null, now);
        event.accountInvitation = invitation;
        return event;
    }

    public static PersonEvent invitationRevoked(RoleAssignment actor, AccountInvitation invitation, Instant now) {
        var event = new PersonEvent(actor, invitation.getPerson(), Action.ACCOUNT_INVITATION_REVOKED, null, now);
        event.accountInvitation = invitation;
        return event;
    }

    /** The actor is the person's own angler assignment; the event stays in the scope of the inviting association. */
    public static PersonEvent linked(RoleAssignment angler, AccountInvitation invitation, PersonAccount account, Instant now) {
        var event = new PersonEvent(angler, invitation.getOrganization(), invitation.getPerson(), Action.ACCOUNT_LINKED, null, now);
        event.accountInvitation = invitation;
        event.personAccount = account;
        return event;
    }

    public static PersonEvent unlinked(RoleAssignment actor, PersonAccount account, String reason, Instant now) {
        if (reason == null || reason.isBlank()) throw new IllegalArgumentException("Unesite razlog promjene, najviše 1000 znakova.");
        var event = new PersonEvent(actor, account.getPerson(), Action.ACCOUNT_UNLINKED, reason, now);
        event.personAccount = account;
        return event;
    }

    public AccountInvitation getAccountInvitation() { return accountInvitation; }
    public PersonAccount getPersonAccount() { return personAccount; }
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
