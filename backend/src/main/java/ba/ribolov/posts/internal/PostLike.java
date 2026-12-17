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
    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    protected PostLike() {}

    PostLike(Post post, ApplicationUser user, Instant now) {
        this.id = UUID.randomUUID();
        this.post = Objects.requireNonNull(post);
        this.user = Objects.requireNonNull(user);
        this.createdAt = Objects.requireNonNull(now);
    }
}
