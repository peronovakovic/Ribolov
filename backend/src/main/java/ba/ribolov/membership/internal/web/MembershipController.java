package ba.ribolov.membership.internal.web;

import ba.ribolov.access.api.OperationalAccess;
import ba.ribolov.membership.internal.application.MembershipRegistry;
import ba.ribolov.membership.model.MembershipStatus;
import java.util.UUID;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.core.oidc.user.OidcUser;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/memberships")
class MembershipController {
    private final MembershipRegistry registry;
    MembershipController(MembershipRegistry registry) { this.registry = registry; }

    @GetMapping
    ResponseEntity<MembershipRegistry.Page<MembershipRegistry.View>> list(@AuthenticationPrincipal OidcUser user,
            @RequestHeader("X-Access-Context") UUID context, @RequestParam(defaultValue = "") String search,
            @RequestParam(required = false) MembershipStatus status, @RequestParam(required = false) UUID person,
            @RequestParam(required = false) Integer year,
            @RequestParam(defaultValue = "0") int page) {
        return response(registry.list(OperationalAccess.Caller.from(user), context, search, status, person, year, page));
    }
    @PostMapping
    ResponseEntity<MembershipRegistry.Details> request(@AuthenticationPrincipal OidcUser user,
            @RequestHeader("X-Access-Context") UUID context, @RequestBody MembershipRegistry.Request request) {
        return ResponseEntity.status(201).cacheControl(CacheControl.noStore())
                .body(registry.request(OperationalAccess.Caller.from(user), context, request));
    }
    @GetMapping("/{id}")
    ResponseEntity<MembershipRegistry.Details> get(@AuthenticationPrincipal OidcUser user,
            @RequestHeader("X-Access-Context") UUID context, @PathVariable UUID id) {
        return response(registry.get(OperationalAccess.Caller.from(user), context, id));
    }
    @PostMapping("/{id}/status")
    ResponseEntity<MembershipRegistry.Details> changeStatus(@AuthenticationPrincipal OidcUser user,
            @RequestHeader("X-Access-Context") UUID context, @PathVariable UUID id, @RequestBody MembershipRegistry.ChangeStatus request) {
        return response(registry.changeStatus(OperationalAccess.Caller.from(user), context, id, request));
    }
    private <T> ResponseEntity<T> response(T body) { return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(body); }
}