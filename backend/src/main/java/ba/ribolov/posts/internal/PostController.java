package ba.ribolov.posts.internal;

import ba.ribolov.access.api.OperationalAccess;
import ba.ribolov.access.api.PortalAccounts;
import java.io.IOException;
import java.io.InputStream;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import org.springframework.core.io.FileSystemResource;
import org.springframework.core.io.Resource;
import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.core.oidc.user.OidcUser;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

/** Posts: published by any signed-in user, shown on the web site of the marked association. */
@RestController
@RequestMapping("/api/v1/posts")
class PostController {
    private final PostBoard board;
    PostController(PostBoard board) { this.board = board; }

    /** Without {@code association} the posts of every association, for the home page; with {@code mine} only one's own. */
    @GetMapping
    ResponseEntity<List<PostBoard.PostView>> list(@AuthenticationPrincipal OidcUser user,
            @RequestParam(required = false) UUID association, @RequestParam(required = false) java.time.Instant before,
            @RequestParam(defaultValue = "false") boolean mine, @RequestParam(required = false) UUID author) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(board.posts(PortalAccounts.Caller.from(user), association, author, before, mine));
    }

    @GetMapping("/mine/count")
    ResponseEntity<java.util.Map<String, Long>> ownCount(@AuthenticationPrincipal OidcUser user) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(java.util.Map.of("posts", board.ownCount(PortalAccounts.Caller.from(user))));
    }

    /** Users shown on the site whose name holds the search, at most twenty. */
    @GetMapping("/authors")
    ResponseEntity<List<PostBoard.AuthorView>> searchAuthors(@AuthenticationPrincipal OidcUser user,
            @RequestParam(required = false) String search) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(board.searchAuthors(PortalAccounts.Caller.from(user), search));
    }

    /** The public profile of a user with shown posts or comments. */
    @GetMapping("/authors/{userId}")
    ResponseEntity<PostBoard.AuthorView> author(@AuthenticationPrincipal OidcUser user, @PathVariable UUID userId) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(board.author(PortalAccounts.Caller.from(user), userId));
    }
    @GetMapping("/authors/{userId}/photo")
    ResponseEntity<byte[]> authorProfilePhoto(@AuthenticationPrincipal OidcUser user, @PathVariable UUID userId) {
        return photo(board.authorPhotoOf(PortalAccounts.Caller.from(user), userId));
    }

    /** A multipart form: the association, the description and the files under {@code files}. */
    @PostMapping(consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    ResponseEntity<PostBoard.PostView> publish(@AuthenticationPrincipal OidcUser user,
            @RequestParam(required = false) UUID association, @RequestParam(required = false) String description,
            @RequestParam(name = "files", required = false) List<MultipartFile> files) {
        var uploads = files == null ? List.<PostBoard.Upload>of() : files.stream().filter(file -> !file.isEmpty())
                .map(file -> (PostBoard.Upload) new PostBoard.Upload() {
                    public long size() { return file.getSize(); }
                    public InputStream open() throws IOException { return file.getInputStream(); }
                }).toList();
        return ResponseEntity.status(201).cacheControl(CacheControl.noStore())
                .body(board.publish(PortalAccounts.Caller.from(user), association, description, uploads));
    }

    /** The author removes their own post; with a role context, the administrator of its association removes it. */
    @PostMapping("/{id}/removal")
    ResponseEntity<Void> remove(@AuthenticationPrincipal OidcUser user, @PathVariable UUID id,
            @RequestHeader(name = "X-Access-Context", required = false) String context,
            @RequestBody(required = false) PostBoard.Removal request) {
        if (context == null || context.isBlank()) board.removeOwn(PortalAccounts.Caller.from(user), id);
        else board.removeAsAdministrator(OperationalAccess.Caller.from(user), UUID.fromString(context), id, request);
        return ResponseEntity.noContent().cacheControl(CacheControl.noStore()).build();
    }

    @PutMapping("/{id}/like")
    ResponseEntity<PostBoard.Reaction> like(@AuthenticationPrincipal OidcUser user, @PathVariable UUID id) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(board.like(PortalAccounts.Caller.from(user), id, true));
    }
    @DeleteMapping("/{id}/like")
    ResponseEntity<PostBoard.Reaction> unlike(@AuthenticationPrincipal OidcUser user, @PathVariable UUID id) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(board.like(PortalAccounts.Caller.from(user), id, false));
    }

    @GetMapping("/{id}/likes")
    ResponseEntity<List<PostBoard.LikerView>> likers(@AuthenticationPrincipal OidcUser user, @PathVariable UUID id) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(board.likers(PortalAccounts.Caller.from(user), id));
    }

    @GetMapping("/{id}/comments")
    ResponseEntity<List<PostBoard.CommentView>> comments(@AuthenticationPrincipal OidcUser user, @PathVariable UUID id) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(board.comments(PortalAccounts.Caller.from(user), id));
    }
    @PostMapping("/{id}/comments")
    ResponseEntity<PostBoard.CommentView> comment(@AuthenticationPrincipal OidcUser user, @PathVariable UUID id,
            @RequestBody PostBoard.NewComment request) {
        return ResponseEntity.status(201).cacheControl(CacheControl.noStore()).body(board.comment(PortalAccounts.Caller.from(user), id, request));
    }
    /** The author removes their own comment; with a role context, the administrator of the post's association removes it. */
    @PostMapping("/{id}/comments/{commentId}/removal")
    ResponseEntity<Void> removeComment(@AuthenticationPrincipal OidcUser user, @PathVariable UUID id, @PathVariable UUID commentId,
            @RequestHeader(name = "X-Access-Context", required = false) String context) {
        if (context == null || context.isBlank()) board.removeOwnComment(PortalAccounts.Caller.from(user), id, commentId);
        else board.removeCommentAsAdministrator(OperationalAccess.Caller.from(user), UUID.fromString(context), id, commentId);
        return ResponseEntity.noContent().cacheControl(CacheControl.noStore()).build();
    }
    @GetMapping("/{id}/comments/{commentId}/author-photo")
    ResponseEntity<byte[]> commentAuthorPhoto(@AuthenticationPrincipal OidcUser user, @PathVariable UUID id, @PathVariable UUID commentId) {
        return photo(board.commentAuthorPhoto(PortalAccounts.Caller.from(user), id, commentId));
    }

    /** The profile photo of the author of a shown post; the address changes with every new photo. */
    @GetMapping("/{id}/author-photo")
    ResponseEntity<byte[]> authorPhoto(@AuthenticationPrincipal OidcUser user, @PathVariable UUID id) {
        return photo(board.authorPhoto(PortalAccounts.Caller.from(user), id));
    }

    private ResponseEntity<byte[]> photo(java.util.Optional<ba.ribolov.access.api.OwnAccounts.Photo> found) {
        return found
                .map(photo -> ResponseEntity.ok().cacheControl(CacheControl.maxAge(Duration.ofDays(30)).cachePrivate())
                        .contentType(MediaType.parseMediaType(photo.contentType()))
                        .header("Content-Security-Policy", "default-src 'none'; sandbox")
                        .header("X-Content-Type-Options", "nosniff")
                        .body(photo.content()))
                .orElseGet(() -> ResponseEntity.notFound().cacheControl(CacheControl.noStore()).build());
    }

    /** A photo or video of a shown post; videos are served in ranges, so they can be played and skipped through. */
    @GetMapping("/{id}/media/{mediaId}")
    ResponseEntity<Resource> media(@AuthenticationPrincipal OidcUser user, @PathVariable UUID id, @PathVariable UUID mediaId) {
        var file = board.media(PortalAccounts.Caller.from(user), id, mediaId);
        return ResponseEntity.ok().cacheControl(CacheControl.maxAge(Duration.ofDays(7)).cachePrivate())
                .contentType(MediaType.parseMediaType(file.contentType()))
                .header("Content-Security-Policy", "default-src 'none'; sandbox")
                .header("X-Content-Type-Options", "nosniff")
                .body(new FileSystemResource(file.path()));
    }
}
