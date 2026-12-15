package ba.ribolov.fieldwork.internal.domain;

import ba.ribolov.access.api.Role;
import ba.ribolov.access.model.RoleAssignment;
import jakarta.persistence.*;
import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/**
 * An addition to a saved inspection (KON-04): the warden corrects or completes their own, the administrator of the
 * association adds an administrative note. Neither changes the original finding, and a supplement never changes.
 */
@Entity
@org.hibernate.annotations.Immutable
@Table(name = "inspection_supplement", schema = "fieldwork")
public class InspectionSupplement {
    public enum Kind { SUPPLEMENT, ADMINISTRATIVE_NOTE }
    public static final int MAX_TEXT = 1000;

    /** Chosen by the client before the first attempt to save, as for an inspection. */
    @Id
    private UUID id;
    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "inspection_id", nullable = false, updatable = false, foreignKey = @ForeignKey(name = "fk_supplement_inspection"))
    private Inspection inspection;
    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 30, updatable = false)
    private Kind kind;
    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "author_id", nullable = false, updatable = false, foreignKey = @ForeignKey(name = "fk_supplement_author"))
    private RoleAssignment author;
    @Column(nullable = false, length = MAX_TEXT, updatable = false)
    private String text;
    @Column(name = "added_at", nullable = false, updatable = false)
    private Instant addedAt;

    protected InspectionSupplement() {}

    public InspectionSupplement(UUID id, Inspection inspection, RoleAssignment author, String text, Instant now) {
        this.id = Objects.requireNonNull(id);
        this.inspection = Objects.requireNonNull(inspection);
        this.author = Objects.requireNonNull(author);
        if (author.getOrganization() == null || !author.getOrganization().getId().equals(inspection.getOrganization().getId()))
            throw new IllegalArgumentException("Kontrolu dopunjava samo udruženje ribočuvara.");
        if (author.getRole() == Role.ASSOCIATION_ADMIN) this.kind = Kind.ADMINISTRATIVE_NOTE;
        else if (author.getRole() == Role.WARDEN && author.getUser().getId().equals(inspection.getInspector().getId())) this.kind = Kind.SUPPLEMENT;
        else throw new IllegalArgumentException("Kontrolu dopunjava ribočuvar koji ju je sačuvao ili administrator udruženja.");
        if (text == null || text.isBlank() || text.strip().length() > MAX_TEXT)
            throw new IllegalArgumentException("Unesite šta se ispravlja ili dopunjava i zašto, najviše " + MAX_TEXT + " znakova.");
        this.text = text.strip();
        this.addedAt = Objects.requireNonNull(now);
    }

    public UUID getId() { return id; }
    public Inspection getInspection() { return inspection; }
    public Kind getKind() { return kind; }
    public RoleAssignment getAuthor() { return author; }
    public String getText() { return text; }
    public Instant getAddedAt() { return addedAt; }
}
