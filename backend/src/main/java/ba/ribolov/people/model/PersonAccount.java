package ba.ribolov.people.model;

import ba.ribolov.access.model.ApplicationUser;
import jakarta.persistence.*;
import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/**
 * Connects a person to the portal account they sign in with. A person has at most one current
 * account and an account belongs to at most one person; ended links stay as history.
 */
@Entity
@org.hibernate.annotations.DynamicUpdate
@Table(name = "person_account", schema = "people")
public class PersonAccount {
    @Id
    private UUID id;
    @Version
    private Long version;
    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "person_id", nullable = false, updatable = false, foreignKey = @ForeignKey(name = "fk_person_account_person"))
    private Person person;
    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "user_id", nullable = false, updatable = false, foreignKey = @ForeignKey(name = "fk_person_account_user"))
    private ApplicationUser user;
    @Column(name = "linked_at", nullable = false, updatable = false)
    private Instant linkedAt;
    @Column(name = "ended_at")
    private Instant endedAt;

    protected PersonAccount() {}

    public PersonAccount(Person person, ApplicationUser user, Instant now) {
        this.person = Objects.requireNonNull(person);
        this.user = Objects.requireNonNull(user);
        this.linkedAt = Objects.requireNonNull(now);
        if (!user.isActive()) throw new IllegalArgumentException("Nalog nije aktivan.");
        this.id = UUID.randomUUID();
    }

    public boolean isCurrent() { return endedAt == null; }

    /** Ending is final; a later connection is a new record made through a new invitation. */
    public void end(Instant at) {
        Objects.requireNonNull(at);
        if (endedAt != null) throw new IllegalStateException("Veza s nalogom je već prekinuta.");
        endedAt = at.isAfter(linkedAt) ? at : linkedAt.plusNanos(1000);
    }

    public UUID getId() { return id; }
    public Long getVersion() { return version; }
    public Person getPerson() { return person; }
    public ApplicationUser getUser() { return user; }
    public Instant getLinkedAt() { return linkedAt; }
    public Instant getEndedAt() { return endedAt; }
}
