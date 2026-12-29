package ba.ribolov.people.model;

import ba.ribolov.access.api.Role;
import ba.ribolov.access.model.RoleAssignment;
import ba.ribolov.organizations.model.Organization;
import ba.ribolov.organizations.model.OrganizationType;
import jakarta.persistence.*;
import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/** Ties a person to an association that recorded them; that association may work with the person's data. */
@Entity
@Table(name = "person_registration", schema = "people",
        uniqueConstraints = @UniqueConstraint(name = "uq_registration", columnNames = {"person_id", "organization_id"}))
public class PersonRegistration {
    @Id
    private UUID id;
    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "person_id", nullable = false, updatable = false, foreignKey = @ForeignKey(name = "fk_registration_person"))
    private Person person;
    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "organization_id", nullable = false, updatable = false, foreignKey = @ForeignKey(name = "fk_registration_organization"))
    private Organization organization;
    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "registered_by_id", nullable = false, updatable = false, foreignKey = @ForeignKey(name = "fk_registration_author"))
    private RoleAssignment registeredBy;
    @Column(name = "registered_at", nullable = false, updatable = false)
    private Instant registeredAt;

    protected PersonRegistration() {}

    public PersonRegistration(Person person, RoleAssignment registeredBy, Instant now) {
        this(person, requireStaff(registeredBy), registeredBy.getOrganization(), now);
    }

    /** The person introduces themselves to an association with their first request; staff check the identity later. */
    public static PersonRegistration byPerson(Person person, RoleAssignment angler, Organization organization, Instant now) {
        if (angler.getRole() != Role.ANGLER) throw new IllegalArgumentException("Osoba se udruženju prijavljuje ulogom ribolovca.");
        if (organization.getType() != OrganizationType.ASSOCIATION || !organization.isActive())
            throw new IllegalArgumentException("Osoba se prijavljuje aktivnom udruženju.");
        return new PersonRegistration(person, angler, organization, now);
    }

    private PersonRegistration(Person person, RoleAssignment registeredBy, Organization organization, Instant now) {
        this.person = Objects.requireNonNull(person);
        this.registeredBy = registeredBy;
        this.registeredAt = Objects.requireNonNull(now);
        this.organization = organization;
        this.id = UUID.randomUUID();
        person.addRegistration(this);
    }

    /** Records of people are kept by the administrator or an operator of an association. */
    public static RoleAssignment requireStaff(RoleAssignment assignment) {
        Objects.requireNonNull(assignment);
        var organization = assignment.getOrganization();
        if ((assignment.getRole() != Role.ASSOCIATION_ADMIN && assignment.getRole() != Role.OPERATOR)
                || organization == null || organization.getType() != OrganizationType.ASSOCIATION)
            throw new IllegalArgumentException("Evidenciju osoba vodi administrator ili operater udruženja.");
        return assignment;
    }

    public UUID getId() { return id; }
    public Person getPerson() { return person; }
    public Organization getOrganization() { return organization; }
    public RoleAssignment getRegisteredBy() { return registeredBy; }
    public Instant getRegisteredAt() { return registeredAt; }
}
