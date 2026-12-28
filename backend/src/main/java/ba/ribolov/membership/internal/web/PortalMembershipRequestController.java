package ba.ribolov.membership.internal.web;

import ba.ribolov.access.api.PortalAccounts;
import ba.ribolov.membership.internal.application.AnglerMembershipRequests;
import java.util.UUID;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.core.oidc.user.OidcUser;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/portal/memberships")
class PortalMembershipRequestController {
    private final AnglerMembershipRequests requests;
    PortalMembershipRequestController(AnglerMembershipRequests requests) { this.requests = requests; }

    @PostMapping("/preview")
    ResponseEntity<AnglerMembershipRequests.Quote> preview(@AuthenticationPrincipal OidcUser user,
            @RequestHeader("X-Access-Context") UUID context, @RequestBody AnglerMembershipRequests.Selection body) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(requests.preview(PortalAccounts.Caller.from(user), context, body));
    }

    @PostMapping
    ResponseEntity<AnglerMembershipRequests.Result> submit(@AuthenticationPrincipal OidcUser user,
            @RequestHeader("X-Access-Context") UUID context, @RequestBody AnglerMembershipRequests.Submit body) {
        return ResponseEntity.status(HttpStatus.CREATED).cacheControl(CacheControl.noStore())
                .body(requests.submit(PortalAccounts.Caller.from(user), context, body));
    }

    @PostMapping("/{id}/withdraw")
    ResponseEntity<AnglerMembershipRequests.Result> withdraw(@AuthenticationPrincipal OidcUser user,
            @RequestHeader("X-Access-Context") UUID context, @PathVariable UUID id, @RequestBody AnglerMembershipRequests.Withdraw body) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(requests.withdraw(PortalAccounts.Caller.from(user), context, id, body));
    }
}
