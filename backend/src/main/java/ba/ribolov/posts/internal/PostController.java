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
            @RequestParam(defaultValue = "false") boolean mine) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(board.posts(PortalAccounts.Caller.from(user), association, before, mine));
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

    /** The profile photo of the author of a shown post; the address changes with every new photo. */
    @GetMapping("/{id}/author-photo")
    ResponseEntity<byte[]> authorPhoto(@AuthenticationPrincipal OidcUser user, @PathVariable UUID id) {
        return board.authorPhoto(PortalAccounts.Caller.from(user), id)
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
