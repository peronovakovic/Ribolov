package ba.ribolov.permits.internal.web;

import ba.ribolov.access.api.OperationalAccess;
import ba.ribolov.permits.internal.application.IssuedPermits;
import ba.ribolov.permits.internal.domain.Permit;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.core.oidc.user.OidcUser;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/permits")
class PermitController {
    private final IssuedPermits permits;
    PermitController(IssuedPermits permits) { this.permits = permits; }

    @GetMapping
    ResponseEntity<IssuedPermits.Page<IssuedPermits.PermitView>> list(@AuthenticationPrincipal OidcUser user,
            @RequestHeader("X-Access-Context") UUID context, @RequestParam(defaultValue = "") String search,
            @RequestParam(required = false) Permit.State state, @RequestParam(defaultValue = "0") int page) {
        return response(HttpStatus.OK, permits.list(OperationalAccess.Caller.from(user), context, search, state, page));
    }
    /** Areas where staff may check a permit: those the association manages or has managed. */
    @GetMapping("/areas")
    ResponseEntity<List<IssuedPermits.AreaView>> areas(@AuthenticationPrincipal OidcUser user, @RequestHeader("X-Access-Context") UUID context) {
        return response(HttpStatus.OK, permits.areas(OperationalAccess.Caller.from(user), context));
    }
    /** Checks a permit by its number for an area and a moment; without a moment for now. Changes nothing. */
    @GetMapping("/check")
    ResponseEntity<IssuedPermits.Check> check(@AuthenticationPrincipal OidcUser user, @RequestHeader("X-Access-Context") UUID context,
            @RequestParam String number, @RequestParam(required = false) UUID areaId, @RequestParam(required = false) Instant at) {
        return response(HttpStatus.OK, permits.check(OperationalAccess.Caller.from(user), context, number, areaId, at));
    }
    @GetMapping("/{id}")
    ResponseEntity<IssuedPermits.Details> get(@AuthenticationPrincipal OidcUser user, @RequestHeader("X-Access-Context") UUID context,
            @PathVariable UUID id) {
        return response(HttpStatus.OK, permits.get(OperationalAccess.Caller.from(user), context, id));
    }
    @PostMapping("/{id}/revocation")
    ResponseEntity<IssuedPermits.Details> revoke(@AuthenticationPrincipal OidcUser user, @RequestHeader("X-Access-Context") UUID context,
            @PathVariable UUID id, @RequestBody IssuedPermits.Revoke request) {
        return response(HttpStatus.OK, permits.revoke(OperationalAccess.Caller.from(user), context, id, request));
    }
    /** Revokes the permit and issues its replacement under the corrected name; returns the new permit. */
    @PostMapping("/{id}/replacement")
    ResponseEntity<IssuedPermits.Details> replace(@AuthenticationPrincipal OidcUser user, @RequestHeader("X-Access-Context") UUID context,
            @PathVariable UUID id, @RequestBody IssuedPermits.Replace request) {
        return response(HttpStatus.OK, permits.replace(OperationalAccess.Caller.from(user), context, id, request));
    }
    private <T> ResponseEntity<T> response(HttpStatus status, T body) {
        return ResponseEntity.status(status).cacheControl(CacheControl.noStore()).body(body);
    }
}
