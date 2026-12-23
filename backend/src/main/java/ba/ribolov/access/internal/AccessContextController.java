package ba.ribolov.access.internal;

import ba.ribolov.access.api.AccessContextView;
import ba.ribolov.access.internal.application.AccessContextService;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.core.oidc.user.OidcUser;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;

@RestController
class AccessContextController {
    private final AccessContextService contexts;

    AccessContextController(AccessContextService contexts) { this.contexts = contexts; }

    @GetMapping("/api/v1/access-contexts")
    ResponseEntity<List<AccessContextView>> webContexts(@AuthenticationPrincipal OidcUser user) {
        return response(contexts.available(user.getIssuer() == null ? null : user.getIssuer().toString(), user.getSubject()));
    }

    @GetMapping("/api/v1/access-contexts/{id}")
    ResponseEntity<AccessContextView> webContext(@AuthenticationPrincipal OidcUser user, @PathVariable UUID id) {
        return response(contexts.require(user.getIssuer() == null ? null : user.getIssuer().toString(), user.getSubject(), id));
    }

    /** The emblem of the context's organization, for an image element; the address changes with every new emblem. */
    @GetMapping("/api/v1/access-contexts/{id}/emblem")
    ResponseEntity<byte[]> webEmblem(@AuthenticationPrincipal OidcUser user, @PathVariable UUID id) {
        return contexts.emblem(user.getIssuer() == null ? null : user.getIssuer().toString(), user.getSubject(), id)
                .map(emblem -> ResponseEntity.ok()
                        .cacheControl(CacheControl.maxAge(Duration.ofDays(30)).cachePrivate())
                        .contentType(MediaType.parseMediaType(emblem.contentType()))
                        .header("Content-Security-Policy", "default-src 'none'; sandbox")
                        .body(emblem.content()))
                .orElseGet(() -> ResponseEntity.notFound().cacheControl(CacheControl.noStore()).build());
    }

    @GetMapping("/api/mobile/v1/access-contexts")
    ResponseEntity<List<AccessContextView>> mobileContexts(@AuthenticationPrincipal Jwt jwt) {
        return response(contexts.available(jwt.getIssuer() == null ? null : jwt.getIssuer().toString(), jwt.getSubject()));
    }

    private <T> ResponseEntity<T> response(T body) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(body);
    }
}
