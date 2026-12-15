package ba.ribolov.permits.internal.web;

import ba.ribolov.access.api.PortalAccounts;
import ba.ribolov.permits.internal.application.AnglerPermits;
import java.util.UUID;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.core.oidc.user.OidcUser;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;

/** The angler's own permits in the portal; the context is the caller's own angler role. */
@RestController
class PortalPermitController {
    private final AnglerPermits permits;
    PortalPermitController(AnglerPermits permits) { this.permits = permits; }

    @GetMapping("/api/v1/portal/permits")
    ResponseEntity<AnglerPermits.Overview> permits(@AuthenticationPrincipal OidcUser user, @RequestHeader("X-Access-Context") UUID context) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(permits.overview(PortalAccounts.Caller.from(user), context));
    }
}
