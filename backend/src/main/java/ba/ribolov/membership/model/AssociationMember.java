package ba.ribolov.membership.model;

import ba.ribolov.people.model.PersonRegistration;
import jakarta.persistence.*;
import java.util.Locale;
import java.util.Objects;
import java.util.UUID;
import org.hibernate.annotations.Generated;
import org.hibernate.generator.EventType;

/** One permanent membership number per person and association, independent of the season or category. */
@Entity
@Table(name = "association_member", schema = "membership")
public class AssociationMember {
    @Id
    private UUID id;
    // A registration is already unique for the pair (person, association).
    @OneToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "registration_id", nullable = false, unique = true, updatable = false,
            foreignKey = @ForeignKey(name = "fk_association_member_registration"))
    private PersonRegistration registration;
    @Generated(event = EventType.INSERT)
    @Column(name = "member_number", nullable = false, unique = true, insertable = false, updatable = false,
            columnDefinition = "bigint generated always as identity")
    private Long memberNumber;

    protected AssociationMember() {}

    public AssociationMember(PersonRegistration registration) {
        this.id = UUID.randomUUID();
        this.registration = Objects.requireNonNull(registration);
    }

    public String displayNumber() { return String.format(Locale.ROOT, "%08d", memberNumber); }
}
