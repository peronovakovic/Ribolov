package ba.ribolov.permits.internal.web;

import ba.ribolov.access.api.PortalAccounts;
import ba.ribolov.permits.internal.application.AnglerPermitRequests;
import java.util.UUID;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.core.oidc.user.OidcUser;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** The angler's own permit requests in the portal; the context is the caller's own angler role. */
@RestController
@RequestMapping("/api/v1/portal/permit-requests")
class PortalPermitRequestController {
    private final AnglerPermitRequests requests;
    PortalPermitRequestController(AnglerPermitRequests requests) { this.requests = requests; }

    @GetMapping
    ResponseEntity<AnglerPermitRequests.Overview> overview(@AuthenticationPrincipal OidcUser user, @RequestHeader("X-Access-Context") UUID context) {
        return response(HttpStatus.OK, requests.overview(PortalAccounts.Caller.from(user), context));
    }
    @GetMapping("/{id}")
    ResponseEntity<AnglerPermitRequests.OwnRequest> get(@AuthenticationPrincipal OidcUser user, @RequestHeader("X-Access-Context") UUID context,
            @PathVariable UUID id) {
        return response(HttpStatus.OK, requests.get(PortalAccounts.Caller.from(user), context, id));
    }
    @PostMapping("/preview")
    ResponseEntity<AnglerPermitRequests.Quote> preview(@AuthenticationPrincipal OidcUser user, @RequestHeader("X-Access-Context") UUID context,
            @RequestBody AnglerPermitRequests.Submit request) {
        return response(HttpStatus.OK, requests.preview(PortalAccounts.Caller.from(user), context, request));
    }
    @PostMapping
    ResponseEntity<AnglerPermitRequests.OwnRequest> create(@AuthenticationPrincipal OidcUser user, @RequestHeader("X-Access-Context") UUID context,
            @RequestBody AnglerPermitRequests.Submit request) {
        return response(HttpStatus.CREATED, requests.create(PortalAccounts.Caller.from(user), context, request));
    }
    @PostMapping("/{id}/withdraw")
    ResponseEntity<AnglerPermitRequests.OwnRequest> withdraw(@AuthenticationPrincipal OidcUser user, @RequestHeader("X-Access-Context") UUID context,
            @PathVariable UUID id, @RequestBody AnglerPermitRequests.Withdraw request) {
        return response(HttpStatus.OK, requests.withdraw(PortalAccounts.Caller.from(user), context, id, request));
    }
    private static <T> ResponseEntity<T> response(HttpStatus status, T body) {
        return ResponseEntity.status(status).cacheControl(CacheControl.noStore()).body(body);
    }
}
