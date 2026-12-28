package ba.ribolov.billing.internal.web;

import ba.ribolov.access.api.PortalAccounts;
import ba.ribolov.billing.internal.application.AnglerMemberships;
import java.util.UUID;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.core.oidc.user.OidcUser;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;

@RestController
class PortalMembershipController {
    private final AnglerMemberships memberships;
    PortalMembershipController(AnglerMemberships memberships) { this.memberships = memberships; }

    @GetMapping("/api/v1/portal/memberships")
    ResponseEntity<AnglerMemberships.Overview> list(@AuthenticationPrincipal OidcUser user, @RequestHeader("X-Access-Context") UUID context) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(memberships.overview(PortalAccounts.Caller.from(user), context));
    }

    @GetMapping("/api/v1/portal/memberships/{id}/card")
    ResponseEntity<AnglerMemberships.Card> card(@AuthenticationPrincipal OidcUser user,
            @RequestHeader("X-Access-Context") UUID context, @PathVariable UUID id) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(memberships.card(PortalAccounts.Caller.from(user), context, id));
    }
}
