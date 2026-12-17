package ba.ribolov.posts.internal;

import ba.ribolov.access.api.OperationalAccess;
import ba.ribolov.access.api.OwnAccounts;
import ba.ribolov.access.api.PortalAccounts;
import ba.ribolov.access.api.Role;
import ba.ribolov.organizations.model.Organization;
import ba.ribolov.organizations.model.OrganizationStatus;
import ba.ribolov.organizations.model.OrganizationType;
import jakarta.persistence.EntityManager;
import jakarta.persistence.EntityNotFoundException;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Posts of photos, videos or both with a description. Any signed-in user publishes one, marked with an active fishing
 * association; without it nothing is published. The posts are shown on the web site of that association. The author
 * removes their own post; the administrator of the marked association removes posts from its site with a reason.
 */
@Service
public class PostBoard {
    public record Media(UUID id, String kind, String contentType, long size) {}
    /**
     * {@code own} marks the caller's own post, which they may remove; {@code authorPhotoUpdatedAt} is null while the
     * author has no profile photo.
     */
    public record PostView(UUID id, UUID associationId, String associationName, UUID authorId, String authorName, Instant authorPhotoUpdatedAt,
                           String description, Instant createdAt, boolean own, List<Media> media, long likes, boolean liked,
                           long comments) {}
    /** The likes of a post after the caller liked it or took the like back. */
    public record Reaction(long likes, boolean liked) {}
    /** {@code own} marks the caller's own comment, which they may remove. */
    public record CommentView(UUID id, UUID authorId, String authorName, Instant authorPhotoUpdatedAt, String text, Instant createdAt, boolean own) {}
    /** The public profile of a user with shown posts or comments: their name, photo and how many posts are shown. */
    public record AuthorView(UUID id, String name, Instant photoUpdatedAt, long posts) {}
    public record NewComment(String text) {}
    /** A user who likes a post; {@code own} marks the caller. */
    public record LikerView(UUID id, String name, Instant photoUpdatedAt, boolean own) {}
    /** One file of a new post, as it was uploaded; its type is read from its content. */
    public interface Upload { long size(); InputStream open() throws IOException; }
    public record Removal(String reason) {}
    public record MediaFile(String contentType, Path path) {}

    static final int PAGE = 50;

    private final EntityManager em;
    private final OwnAccounts own;
    private final PortalAccounts portal;
    private final OperationalAccess operational;
    private final MediaStore store;
    private final TransactionTemplate transaction;
    private final TransactionTemplate reading;
    private final Clock clock;

    PostBoard(EntityManager em, OwnAccounts own, PortalAccounts portal, OperationalAccess operational, MediaStore store,
              PlatformTransactionManager transactions, Clock clock) {
        this.em = em; this.own = own; this.portal = portal; this.operational = operational; this.store = store; this.clock = clock;
        this.transaction = new TransactionTemplate(transactions);
        this.reading = new TransactionTemplate(transactions);
        this.reading.setReadOnly(true);
    }

    /**
     * Publishes a post. The files are written first, each under a random key, and the post with them in one transaction;
     * if it is not published, the files are deleted again.
     */
    public PostView publish(PortalAccounts.Caller caller, UUID associationId, String description, List<? extends Upload> uploads) {
        if (associationId == null) throw new IllegalArgumentException("Označite ribolovačko udruženje na koje se post odnosi.");
        var text = PostRules.description(description);
        if (uploads == null || uploads.isEmpty()) throw new IllegalArgumentException("Dodajte barem jednu sliku ili video.");
        if (uploads.size() > PostRules.MAX_FILES) throw new IllegalArgumentException("Post može imati najviše 10 slika i videa.");
        if (uploads.stream().mapToLong(Upload::size).sum() > PostRules.MAX_TOTAL)
            throw new IllegalArgumentException("Post može imati ukupno najviše 100 MB.");
        var media = new ArrayList<PostRules.Media>();
        var keys = new ArrayList<String>();
        try {
            for (var upload : uploads) {
                try (var head = upload.open()) { media.add(PostRules.media(head, upload.size())); }
                try (var content = upload.open()) { keys.add(store.write(content)); }
            }
            return transaction.execute(status -> {
                // The association is read as the web site shows it; the post is written as the caller's own.
                portal.requireSiteReader(caller);
                var association = em.find(Organization.class, associationId);
                if (association == null || association.getType() != OrganizationType.ASSOCIATION || association.getStatus() != OrganizationStatus.ACTIVE)
                    throw new IllegalArgumentException("Odaberite aktivno ribolovačko udruženje.");
                var author = own.ensureAccount(caller);
                var post = new Post(author, association, text, now());
                for (int i = 0; i < media.size(); i++) new PostMedia(post, i, media.get(i), keys.get(i));
                em.persist(post);
                em.flush();
                return view(post, true, own.photo(caller).map(OwnAccounts.Photo::updatedAt).orElse(null), 0, false, 0);
            });
        } catch (IOException error) {
            keys.forEach(store::delete);
            throw new IllegalStateException("Fajlovi nisu sačuvani. Pokušajte ponovo.", error);
        } catch (RuntimeException error) {
            keys.forEach(store::delete);
            throw error;
        }
    }

    /**
     * The shown posts, newest first: of every active association on the home page, or of one on its web site; with
     * {@code mine} only the caller's own, for their profile. A page holds {@link #PAGE} posts; {@code before} continues
     * with those published earlier.
     */
    public List<PostView> posts(PortalAccounts.Caller caller, UUID associationId, Instant before, boolean mine) {
        return posts(caller, associationId, null, before, mine);
    }

    /** As above; with {@code authorId} only the shown posts of that user, for their public profile. */
    public List<PostView> posts(PortalAccounts.Caller caller, UUID associationId, UUID authorId, Instant before, boolean mine) {
        return reading.execute(status -> {
            var me = own.account(caller).map(user -> user.getId()).orElse(null);
            if (mine && me == null) return List.<PostView>of();
            portal.requireSiteReader(caller);
            Organization association = null;
            if (associationId != null) {
                association = em.find(Organization.class, associationId);
                if (association == null || association.getType() != OrganizationType.ASSOCIATION || association.getStatus() != OrganizationStatus.ACTIVE)
                    throw new EntityNotFoundException("Udruženje nije dostupno.");
            }
            // Row policies keep to posts not removed whose association is active.
            var query = em.createQuery("select p from Post p join fetch p.organization o where p.removedAt is null"
                            + " and o.type = :type and o.status = :status"
                            + (association == null ? "" : " and p.organization = :association")
                            + (mine ? " and p.author.id = :me" : "")
                            + (authorId == null ? "" : " and p.author.id = :author")
                            + (before == null ? "" : " and p.createdAt < :before")
                            + " order by p.createdAt desc, p.id", Post.class)
                    .setParameter("type", OrganizationType.ASSOCIATION).setParameter("status", OrganizationStatus.ACTIVE);
            if (association != null) query.setParameter("association", association);
            if (mine) query.setParameter("me", me);
            if (authorId != null) query.setParameter("author", authorId);
            if (before != null) query.setParameter("before", before);
            var posts = query.setMaxResults(PAGE).getResultList();
            if (!posts.isEmpty()) em.createQuery("select m from PostMedia m where m.post in :posts", PostMedia.class)
                    .setParameter("posts", posts).getResultList();
            var photos = own.photoUpdates(posts.stream().map(post -> post.getAuthor().getId()).distinct().toList());
            var likes = counts("select l.post.id, count(l) from PostLike l where l.post in :posts group by l.post.id", posts);
            var comments = counts("select c.post.id, count(c) from PostComment c where c.post in :posts and c.removedAt is null group by c.post.id", posts);
            var liked = posts.isEmpty() || me == null ? java.util.Set.<UUID>of() : new java.util.HashSet<>(em.createQuery(
                            "select l.post.id from PostLike l where l.post in :posts and l.user.id = :me", UUID.class)
                    .setParameter("posts", posts).setParameter("me", me).getResultList());
            return posts.stream().map(post -> view(post, me != null && me.equals(post.getAuthor().getId()), photos.get(post.getAuthor().getId()),
                    likes.getOrDefault(post.getId(), 0L), liked.contains(post.getId()), comments.getOrDefault(post.getId(), 0L))).toList();
        });
    }

    /** A file of a post shown on the web site. */
    public MediaFile media(PortalAccounts.Caller caller, UUID postId, UUID mediaId) {
        return reading.execute(status -> {
            portal.requireSiteReader(caller);
            var item = em.find(PostMedia.class, mediaId);
            if (item == null || !item.getPost().getId().equals(postId)) throw new EntityNotFoundException("Fajl nije dostupan.");
            return new MediaFile(item.getContentType(), store.path(item.getStorageKey()));
        });
    }

    /** The author removes their own post. */
    public void removeOwn(PortalAccounts.Caller caller, UUID postId) {
        transaction.executeWithoutResult(status -> {
            var me = own.account(caller).orElseThrow(() -> new EntityNotFoundException("Post nije dostupan."));
            var post = em.find(Post.class, postId);
            if (post == null || !post.getAuthor().getId().equals(me.getId())) throw new EntityNotFoundException("Post nije dostupan.");
            post.removeByAuthor(now());
            em.flush();
        });
    }

    /** The administrator of the marked association removes a post from its site, with a reason. */
    public void removeAsAdministrator(OperationalAccess.Caller caller, UUID contextId, UUID postId, Removal request) {
        transaction.executeWithoutResult(status -> {
            var administrator = operational.require(caller, contextId, Set.of(Role.ASSOCIATION_ADMIN));
            var post = em.find(Post.class, postId);
            if (post == null || !post.getOrganization().getId().equals(administrator.getOrganization().getId()))
                throw new EntityNotFoundException("Post nije dostupan.");
            if (post.getRemovedAt() != null) throw new IllegalStateException("Post je već uklonjen.");
            post.removeByAdministrator(administrator, request == null ? null : request.reason(), now());
            em.flush();
        });
    }

    /**
     * The public profile of a user: shown only while they have a shown post or comment, with the name they last showed
     * there. Nothing else of their account is shown.
     */
    public AuthorView author(PortalAccounts.Caller caller, UUID userId) {
        return reading.execute(status -> {
            portal.requireSiteReader(caller);
            String shown = " and p.removedAt is null and o.type = :type and o.status = :status";
            long count = em.createQuery("select count(p) from Post p join p.organization o where p.author.id = :user" + shown, Long.class)
                    .setParameter("user", userId).setParameter("type", OrganizationType.ASSOCIATION)
                    .setParameter("status", OrganizationStatus.ACTIVE).getSingleResult();
            var name = em.createQuery("select p.authorName from Post p join p.organization o where p.author.id = :user" + shown
                            + " order by p.createdAt desc", String.class)
                    .setParameter("user", userId).setParameter("type", OrganizationType.ASSOCIATION)
                    .setParameter("status", OrganizationStatus.ACTIVE).setMaxResults(1).getResultStream().findFirst()
                    .or(() -> em.createQuery("select c.authorName from PostComment c join c.post p join p.organization o"
                                    + " where c.author.id = :user and c.removedAt is null" + shown + " order by c.createdAt desc", String.class)
                            .setParameter("user", userId).setParameter("type", OrganizationType.ASSOCIATION)
                            .setParameter("status", OrganizationStatus.ACTIVE).setMaxResults(1).getResultStream().findFirst())
                    .or(() -> em.createQuery("select l.userName from PostLike l join l.post p join p.organization o"
                                    + " where l.user.id = :user" + shown + " order by l.createdAt desc", String.class)
                            .setParameter("user", userId).setParameter("type", OrganizationType.ASSOCIATION)
                            .setParameter("status", OrganizationStatus.ACTIVE).setMaxResults(1).getResultStream().findFirst())
                    .orElseThrow(() -> new EntityNotFoundException("Profil nije dostupan."));
            var photo = own.photoUpdates(List.of(userId)).get(userId);
            return new AuthorView(userId, name, photo, count);
        });
    }

    /** At most this many users are found by a search. */
    static final int SEARCH_LIMIT = 20;

    /**
     * Finds users by name among those shown on the site by a post, comment or like, with the name they last showed there;
     * letters are compared without case and diacritics ("sar" finds "Šarić"). Nobody else is found.
     */
    public List<AuthorView> searchAuthors(PortalAccounts.Caller caller, String search) {
        String wanted = fold(search == null ? "" : search.strip());
        if (wanted.isEmpty()) return List.of();
        return reading.execute(status -> {
            portal.requireSiteReader(caller);
            String shown = " and p.removedAt is null and o.type = :type and o.status = :status";
            var names = new java.util.HashMap<UUID, Object[]>();   // user -> {name, time}
            var posts = new java.util.HashMap<UUID, Long>();
            java.util.function.Consumer<Object[]> keep = row -> {
                var known = names.get((UUID) row[0]);
                if (known == null || ((Instant) row[2]).isAfter((Instant) known[1])) names.put((UUID) row[0], new Object[] {row[1], row[2]});
            };
            for (String query : List.of(
                    "select p.author.id, p.authorName, p.createdAt from Post p join p.organization o where 1 = 1" + shown,
                    "select c.author.id, c.authorName, c.createdAt from PostComment c join c.post p join p.organization o where c.removedAt is null" + shown,
                    "select l.user.id, l.userName, l.createdAt from PostLike l join l.post p join p.organization o where 1 = 1" + shown)) {
                em.createQuery(query, Object[].class).setParameter("type", OrganizationType.ASSOCIATION)
                        .setParameter("status", OrganizationStatus.ACTIVE).getResultList().forEach(row -> {
                            keep.accept(row);
                            if (query.startsWith("select p.")) posts.merge((UUID) row[0], 1L, Long::sum);
                        });
            }
            var found = names.entrySet().stream().filter(entry -> fold((String) entry.getValue()[0]).contains(wanted))
                    .sorted(java.util.Comparator.comparing(entry -> fold((String) entry.getValue()[0])))
                    .limit(SEARCH_LIMIT).toList();
            var photos = own.photoUpdates(found.stream().map(java.util.Map.Entry::getKey).toList());
            return found.stream().map(entry -> new AuthorView(entry.getKey(), (String) entry.getValue()[0], photos.get(entry.getKey()),
                    posts.getOrDefault(entry.getKey(), 0L))).toList();
        });
    }

    /** Lower case without diacritics; đ is dj, as in the association picker. */
    static String fold(String value) {
        return java.text.Normalizer.normalize(value.toLowerCase(java.util.Locale.ROOT).replace("đ", "dj"), java.text.Normalizer.Form.NFD)
                .replaceAll("\\p{M}", "");
    }

    /** How many of the caller's own posts are shown, for their profile. */
    public long ownCount(PortalAccounts.Caller caller) {
        return reading.execute(status -> {
            var me = own.account(caller).map(user -> user.getId()).orElse(null);
            if (me == null) return 0L;
            portal.requireSiteReader(caller);
            return em.createQuery("select count(p) from Post p join p.organization o where p.author.id = :me and p.removedAt is null"
                            + " and o.type = :type and o.status = :status", Long.class)
                    .setParameter("me", me).setParameter("type", OrganizationType.ASSOCIATION)
                    .setParameter("status", OrganizationStatus.ACTIVE).getSingleResult();
        });
    }

    /** The profile photo of a user with shown posts or comments. */
    public java.util.Optional<OwnAccounts.Photo> authorPhotoOf(PortalAccounts.Caller caller, UUID userId) {
        return reading.execute(status -> {
            portal.requireSiteReader(caller);
            return own.photoOf(userId);
        });
    }

    /** The profile photo of the author of a shown post. */
    public java.util.Optional<OwnAccounts.Photo> authorPhoto(PortalAccounts.Caller caller, UUID postId) {
        return reading.execute(status -> {
            portal.requireSiteReader(caller);
            var post = em.find(Post.class, postId);
            if (post == null) throw new EntityNotFoundException("Post nije dostupan.");
            return own.photoOf(post.getAuthor().getId());
        });
    }

    /** Likes or takes back the like of a shown post. */
    public Reaction like(PortalAccounts.Caller caller, UUID postId, boolean like) {
        return transaction.execute(status -> {
            var post = shown(caller, postId);
            var user = own.ensureAccount(caller);
            var existing = em.createQuery("select l from PostLike l where l.post = :post and l.user = :user", PostLike.class)
                    .setParameter("post", post).setParameter("user", user).getResultStream().findFirst();
            if (like && existing.isEmpty()) em.persist(new PostLike(post, user, now()));
            if (!like) existing.ifPresent(em::remove);
            em.flush();
            portal.requireSiteReader(caller);
            long likes = em.createQuery("select count(l) from PostLike l where l.post = :post", Long.class).setParameter("post", post).getSingleResult();
            return new Reaction(likes, like);
        });
    }

    /** Who likes a shown post, the latest first. */
    public List<LikerView> likers(PortalAccounts.Caller caller, UUID postId) {
        return reading.execute(status -> {
            var me = own.account(caller).map(user -> user.getId()).orElse(null);
            var post = shown(caller, postId);
            var likes = em.createQuery("select l from PostLike l where l.post = :post order by l.createdAt desc, l.id", PostLike.class)
                    .setParameter("post", post).getResultList();
            var photos = own.photoUpdates(likes.stream().map(like -> like.getUser().getId()).distinct().toList());
            return likes.stream().map(like -> new LikerView(like.getUser().getId(), like.getUserName(), photos.get(like.getUser().getId()),
                    me != null && me.equals(like.getUser().getId()))).toList();
        });
    }

    /** The comments shown on a post, oldest first. */
    public List<CommentView> comments(PortalAccounts.Caller caller, UUID postId) {
        return reading.execute(status -> {
            var me = own.account(caller).map(user -> user.getId()).orElse(null);
            var post = shown(caller, postId);
            var comments = em.createQuery("select c from PostComment c where c.post = :post and c.removedAt is null order by c.createdAt, c.id",
                    PostComment.class).setParameter("post", post).getResultList();
            var photos = own.photoUpdates(comments.stream().map(comment -> comment.getAuthor().getId()).distinct().toList());
            return comments.stream().map(comment -> comment(comment, me != null && me.equals(comment.getAuthor().getId()),
                    photos.get(comment.getAuthor().getId()))).toList();
        });
    }

    /** Comments on a shown post as the caller. */
    public CommentView comment(PortalAccounts.Caller caller, UUID postId, NewComment request) {
        return transaction.execute(status -> {
            var post = shown(caller, postId);
            var comment = new PostComment(post, own.ensureAccount(caller), request == null ? null : request.text(), now());
            em.persist(comment);
            em.flush();
            return comment(comment, true, own.photo(caller).map(OwnAccounts.Photo::updatedAt).orElse(null));
        });
    }

    /** The author removes their own comment. */
    public void removeOwnComment(PortalAccounts.Caller caller, UUID postId, UUID commentId) {
        transaction.executeWithoutResult(status -> {
            var me = own.account(caller).orElseThrow(() -> new EntityNotFoundException("Komentar nije dostupan."));
            // Compared by keys, since another user's post is not read as one's own.
            var comment = em.createQuery("select c from PostComment c where c.id = :id and c.post.id = :post and c.author.id = :me",
                            PostComment.class)
                    .setParameter("id", commentId).setParameter("post", postId).setParameter("me", me.getId())
                    .getResultStream().findFirst().orElseThrow(() -> new EntityNotFoundException("Komentar nije dostupan."));
            comment.removeByAuthor(now());
            em.flush();
        });
    }

    /** The administrator of the post's association removes a comment on it. */
    public void removeCommentAsAdministrator(OperationalAccess.Caller caller, UUID contextId, UUID postId, UUID commentId) {
        transaction.executeWithoutResult(status -> {
            var administrator = operational.require(caller, contextId, Set.of(Role.ASSOCIATION_ADMIN));
            var comment = em.find(PostComment.class, commentId);
            if (comment == null || !comment.getPost().getId().equals(postId)
                    || !comment.getPost().getOrganization().getId().equals(administrator.getOrganization().getId()))
                throw new EntityNotFoundException("Komentar nije dostupan.");
            comment.removeByAdministrator(administrator, now());
            em.flush();
        });
    }

    /** The profile photo of the author of a shown comment. */
    public java.util.Optional<OwnAccounts.Photo> commentAuthorPhoto(PortalAccounts.Caller caller, UUID postId, UUID commentId) {
        return reading.execute(status -> {
            shown(caller, postId);
            var comment = em.find(PostComment.class, commentId);
            if (comment == null || !comment.getPost().getId().equals(postId)) throw new EntityNotFoundException("Komentar nije dostupan.");
            return own.photoOf(comment.getAuthor().getId());
        });
    }

    /** A post shown on the site, read as the site shows it. */
    private Post shown(PortalAccounts.Caller caller, UUID postId) {
        portal.requireSiteReader(caller);
        var post = postId == null ? null : em.find(Post.class, postId);
        if (post == null) throw new EntityNotFoundException("Post nije dostupan.");
        return post;
    }

    private java.util.Map<UUID, Long> counts(String query, List<Post> posts) {
        var found = new java.util.HashMap<UUID, Long>();
        if (!posts.isEmpty()) em.createQuery(query, Object[].class).setParameter("posts", posts).getResultList()
                .forEach(row -> found.put((UUID) row[0], (Long) row[1]));
        return found;
    }

    private CommentView comment(PostComment comment, boolean own, Instant photo) {
        return new CommentView(comment.getId(), comment.getAuthor().getId(), comment.getAuthorName(), photo, comment.getText(), comment.getCreatedAt(), own);
    }

    private PostView view(Post post, boolean own, Instant authorPhoto, long likes, boolean liked, long comments) {
        var association = post.getOrganization();
        return new PostView(post.getId(), association.getId(), association.getName(), post.getAuthor().getId(), post.getAuthorName(), authorPhoto, post.getDescription(),
                post.getCreatedAt(), own, post.getMedia().stream()
                .map(m -> new Media(m.getId(), m.getKind().name(), m.getContentType(), m.getSizeBytes())).toList(), likes, liked, comments);
    }
    private Instant now() { return clock.instant().truncatedTo(ChronoUnit.MICROS); }
}
