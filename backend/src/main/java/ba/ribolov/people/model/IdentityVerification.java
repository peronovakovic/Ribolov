package ba.ribolov.people.model;

import ba.ribolov.access.model.RoleAssignment;
import jakarta.persistence.*;
import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/** One in-person identity check; the rows form the history and are never changed. */
@Entity
@Table(name = "identity_verification", schema = "people")
public class IdentityVerification {
    @Id
    private UUID id;
    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "person_id", nullable = false, updatable = false, foreignKey = @ForeignKey(name = "fk_verification_person"))
    private Person person;
    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "verified_by_id", nullable = false, updatable = false, foreignKey = @ForeignKey(name = "fk_verification_author"))
    private RoleAssignment verifiedBy;
    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 30, updatable = false)
    private VerificationMethod method;
    @Column(name = "verified_at", nullable = false, updatable = false)
    private Instant verifiedAt;
    @Column(length = 500, updatable = false)
    private String note;

    protected IdentityVerification() {}

    public IdentityVerification(Person person, RoleAssignment verifiedBy, VerificationMethod method, String note, Instant now) {
        this.person = Objects.requireNonNull(person);
        this.verifiedBy = PersonRegistration.requireStaff(verifiedBy);
        this.verifiedAt = Objects.requireNonNull(now);
        if (method == null) throw new IllegalArgumentException("Odaberite način provjere identiteta.");
        String text = note == null || note.isBlank() ? null : note.strip();
        if (text != null && text.length() > 500) throw new IllegalArgumentException("Napomena može imati najviše 500 znakova.");
        if (method == VerificationMethod.OTHER && text == null)
            throw new IllegalArgumentException("Za drugi način provjere opišite kako je identitet provjeren.");
        this.id = UUID.randomUUID();
        this.method = method;
        this.note = text;
        person.verified(this);
    }

    public UUID getId() { return id; }
    public Person getPerson() { return person; }
    public RoleAssignment getVerifiedBy() { return verifiedBy; }
    public VerificationMethod getMethod() { return method; }
    public Instant getVerifiedAt() { return verifiedAt; }
    public String getNote() { return note; }
}
