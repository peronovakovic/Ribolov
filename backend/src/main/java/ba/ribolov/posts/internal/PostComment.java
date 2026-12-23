package ba.ribolov.posts.internal;

import ba.ribolov.access.model.ApplicationUser;
import ba.ribolov.access.model.RoleAssignment;
import jakarta.persistence.*;
import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/** A comment on a post. It is removed by its author or by the administrator of the post's association, never deleted. */
@Entity
@Table(name = "post_comment", schema = "posts")
class PostComment {
    static final int MAX_TEXT = 1000;

    @Id
    private UUID id;
    @Version
    private Long version;
    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "post_id", nullable = false, updatable = false)
    private Post post;
    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "author_id", nullable = false, updatable = false)
    private ApplicationUser author;
    @Column(name = "author_name", nullable = false, length = 240, updatable = false)
    private String authorName;
    @Column(nullable = false, length = MAX_TEXT, updatable = false)
    private String text;
    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;
    @Column(name = "removed_at")
    private Instant removedAt;
    @Column(name = "removed_by_author")
    private Boolean removedByAuthor;
    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "removed_by_id")
    private RoleAssignment removedBy;

    protected PostComment() {}

    PostComment(Post post, ApplicationUser author, String text, Instant now) {
        this.id = UUID.randomUUID();
        this.post = Objects.requireNonNull(post);
        this.author = Objects.requireNonNull(author);
        String name = author.getDisplayName() == null || author.getDisplayName().isBlank() ? "Korisnik" : author.getDisplayName().strip();
        this.authorName = name.length() > 240 ? name.substring(0, 240) : name;
        if (text == null || text.isBlank()) throw new IllegalArgumentException("Napišite komentar.");
        if (text.strip().length() > MAX_TEXT) throw new IllegalArgumentException("Komentar može imati najviše 1000 znakova.");
        this.text = text.strip();
        this.createdAt = Objects.requireNonNull(now);
    }

    void removeByAuthor(Instant now) {
        requireShown();
        removedAt = Objects.requireNonNull(now);
        removedByAuthor = true;
    }

    void removeByAdministrator(RoleAssignment administrator, Instant now) {
        requireShown();
        removedAt = Objects.requireNonNull(now);
        removedByAuthor = false;
        removedBy = Objects.requireNonNull(administrator);
    }

    private void requireShown() { if (removedAt != null) throw new IllegalStateException("Komentar je već uklonjen."); }

    UUID getId() { return id; }
    Post getPost() { return post; }
    ApplicationUser getAuthor() { return author; }
    String getAuthorName() { return authorName; }
    String getText() { return text; }
    Instant getCreatedAt() { return createdAt; }
    Instant getRemovedAt() { return removedAt; }
}
