package ba.ribolov.posts.internal;

import ba.ribolov.access.model.ApplicationUser;
import jakarta.persistence.*;
import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/** One user's like of a post; a user likes a post once and may take it back. */
@Entity
@Table(name = "post_like", schema = "posts")
class PostLike {
    @Id
    private UUID id;
    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "post_id", nullable = false, updatable = false)
    private Post post;
    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "user_id", nullable = false, updatable = false)
    private ApplicationUser user;
    /** The user's name when they liked the post. */
    @Column(name = "user_name", nullable = false, length = 240, updatable = false)
    private String userName;
    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    protected PostLike() {}

    PostLike(Post post, ApplicationUser user, Instant now) {
        this.id = UUID.randomUUID();
        this.post = Objects.requireNonNull(post);
        this.user = Objects.requireNonNull(user);
        String name = user.getDisplayName() == null || user.getDisplayName().isBlank() ? "Korisnik" : user.getDisplayName().strip();
        this.userName = name.length() > 240 ? name.substring(0, 240) : name;
        this.createdAt = Objects.requireNonNull(now);
    }

    ApplicationUser getUser() { return user; }
    String getUserName() { return userName; }
    Instant getCreatedAt() { return createdAt; }
}
