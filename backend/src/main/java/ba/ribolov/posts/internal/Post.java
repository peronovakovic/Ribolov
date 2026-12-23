package ba.ribolov.posts.internal;

import ba.ribolov.access.model.ApplicationUser;
import ba.ribolov.access.model.RoleAssignment;
import ba.ribolov.organizations.model.Organization;
import jakarta.persistence.*;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/** A post of photos, videos or both with a description, marked with the association it is about. */
@Entity
@Table(name = "post", schema = "posts")
class Post {
    static final int MAX_DESCRIPTION = 2000;

    @Id
    private UUID id;
    @Version
    private Long version;
    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "author_id", nullable = false, updatable = false)
    private ApplicationUser author;
    @Column(name = "author_name", nullable = false, length = 240, updatable = false)
    private String authorName;
    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "organization_id", nullable = false, updatable = false)
    private Organization organization;
    @Column(nullable = false, length = MAX_DESCRIPTION, updatable = false)
    private String description;
    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;
    @Column(name = "removed_at")
    private Instant removedAt;
    @Column(name = "removed_by_author")
    private Boolean removedByAuthor;
    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "removed_by_id")
    private RoleAssignment removedBy;
    @Column(name = "removal_reason", length = 500)
    private String removalReason;
    @OneToMany(mappedBy = "post", cascade = CascadeType.PERSIST)
    @OrderBy("position")
    private List<PostMedia> media = new ArrayList<>();

    protected Post() {}

    Post(ApplicationUser author, Organization organization, String description, Instant now) {
        this.id = UUID.randomUUID();
        this.author = Objects.requireNonNull(author);
        String name = author.getDisplayName() == null || author.getDisplayName().isBlank() ? "Korisnik" : author.getDisplayName().strip();
        this.authorName = name.length() > 240 ? name.substring(0, 240) : name;
        if (organization == null) throw new IllegalArgumentException("Označite ribolovačko udruženje na koje se post odnosi.");
        this.organization = organization;
        this.description = PostRules.description(description);
        this.createdAt = Objects.requireNonNull(now);
    }

    void add(PostMedia item) { media.add(item); }

    void removeByAuthor(Instant now) {
        requireShown();
        removedAt = Objects.requireNonNull(now);
        removedByAuthor = true;
    }

    void removeByAdministrator(RoleAssignment administrator, String reason, Instant now) {
        requireShown();
        if (reason == null || reason.isBlank() || reason.strip().length() > 500)
            throw new IllegalArgumentException("Navedite razlog uklanjanja, do 500 znakova.");
        removedAt = Objects.requireNonNull(now);
        removedByAuthor = false;
        removedBy = Objects.requireNonNull(administrator);
        removalReason = reason.strip();
    }

    private void requireShown() { if (removedAt != null) throw new IllegalStateException("Post je već uklonjen."); }

    UUID getId() { return id; }
    ApplicationUser getAuthor() { return author; }
    String getAuthorName() { return authorName; }
    Organization getOrganization() { return organization; }
    String getDescription() { return description; }
    Instant getCreatedAt() { return createdAt; }
    Instant getRemovedAt() { return removedAt; }
    List<PostMedia> getMedia() { return Collections.unmodifiableList(media); }
}
