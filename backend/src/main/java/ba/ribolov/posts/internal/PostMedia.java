package ba.ribolov.posts.internal;

import jakarta.persistence.*;
import java.util.Objects;
import java.util.UUID;

/** One photo or video of a post; the file itself is in the media directory under its storage key. */
@Entity
@Table(name = "post_media", schema = "posts")
class PostMedia {
    enum Kind { IMAGE, VIDEO }

    @Id
    private UUID id;
    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "post_id", nullable = false, updatable = false)
    private Post post;
    @Column(nullable = false, updatable = false)
    private int position;
    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 10, updatable = false)
    private Kind kind;
    @Column(name = "content_type", nullable = false, length = 30, updatable = false)
    private String contentType;
    @Column(name = "size_bytes", nullable = false, updatable = false)
    private long sizeBytes;
    @Column(name = "storage_key", nullable = false, length = 100, updatable = false)
    private String storageKey;

    protected PostMedia() {}

    PostMedia(Post post, int position, PostRules.Media media, String storageKey) {
        this.id = UUID.randomUUID();
        this.post = Objects.requireNonNull(post);
        this.position = position;
        this.kind = media.kind();
        this.contentType = media.contentType();
        this.sizeBytes = media.size();
        this.storageKey = Objects.requireNonNull(storageKey);
        post.add(this);
    }

    UUID getId() { return id; }
    Post getPost() { return post; }
    int getPosition() { return position; }
    Kind getKind() { return kind; }
    String getContentType() { return contentType; }
    long getSizeBytes() { return sizeBytes; }
    String getStorageKey() { return storageKey; }
}
