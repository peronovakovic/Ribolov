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
    public record PostView(UUID id, UUID associationId, String associationName, String authorName, Instant authorPhotoUpdatedAt,
                           String description, Instant createdAt, boolean own, List<Media> media) {}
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
                return view(post, true, own.photo(caller).map(OwnAccounts.Photo::updatedAt).orElse(null));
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
                            + (before == null ? "" : " and p.createdAt < :before")
                            + " order by p.createdAt desc, p.id", Post.class)
                    .setParameter("type", OrganizationType.ASSOCIATION).setParameter("status", OrganizationStatus.ACTIVE);
            if (association != null) query.setParameter("association", association);
            if (mine) query.setParameter("me", me);
            if (before != null) query.setParameter("before", before);
            var posts = query.setMaxResults(PAGE).getResultList();
            if (!posts.isEmpty()) em.createQuery("select m from PostMedia m where m.post in :posts", PostMedia.class)
                    .setParameter("posts", posts).getResultList();
            var photos = own.photoUpdates(posts.stream().map(post -> post.getAuthor().getId()).distinct().toList());
            return posts.stream().map(post -> view(post, me != null && me.equals(post.getAuthor().getId()), photos.get(post.getAuthor().getId()))).toList();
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

    /** The profile photo of the author of a shown post. */
    public java.util.Optional<OwnAccounts.Photo> authorPhoto(PortalAccounts.Caller caller, UUID postId) {
        return reading.execute(status -> {
            portal.requireSiteReader(caller);
            var post = em.find(Post.class, postId);
            if (post == null) throw new EntityNotFoundException("Post nije dostupan.");
            return own.photoOf(post.getAuthor().getId());
        });
    }

    private PostView view(Post post, boolean own, Instant authorPhoto) {
        var association = post.getOrganization();
        return new PostView(post.getId(), association.getId(), association.getName(), post.getAuthorName(), authorPhoto, post.getDescription(),
                post.getCreatedAt(), own, post.getMedia().stream()
                .map(m -> new Media(m.getId(), m.getKind().name(), m.getContentType(), m.getSizeBytes())).toList());
    }
    private Instant now() { return clock.instant().truncatedTo(ChronoUnit.MICROS); }
}
