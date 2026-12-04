package ba.ribolov.people.internal.web;

import ba.ribolov.access.api.OperationalAccess;
import ba.ribolov.people.internal.application.PersonRegistry;
import java.util.UUID;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.core.oidc.user.OidcUser;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/people")
class PeopleController {
    private final PersonRegistry registry;
    PeopleController(PersonRegistry registry) { this.registry = registry; }

    @GetMapping
    ResponseEntity<PersonRegistry.Page<PersonRegistry.View>> list(@AuthenticationPrincipal OidcUser user,
            @RequestHeader("X-Access-Context") UUID context, @RequestParam(defaultValue = "") String search,
            @RequestParam(defaultValue = "0") int page) {
        return response(registry.list(OperationalAccess.Caller.from(user), context, search, page));
    }
    @PostMapping
    ResponseEntity<PersonRegistry.Details> register(@AuthenticationPrincipal OidcUser user,
            @RequestHeader("X-Access-Context") UUID context, @RequestBody PersonRegistry.Register request) {
        return ResponseEntity.status(201).cacheControl(CacheControl.noStore())
                .body(registry.register(OperationalAccess.Caller.from(user), context, request));
    }
    @GetMapping("/{id}")
    ResponseEntity<PersonRegistry.Details> get(@AuthenticationPrincipal OidcUser user,
            @RequestHeader("X-Access-Context") UUID context, @PathVariable UUID id) {
        return response(registry.get(OperationalAccess.Caller.from(user), context, id));
    }
    @PutMapping("/{id}")
    ResponseEntity<PersonRegistry.Details> update(@AuthenticationPrincipal OidcUser user,
            @RequestHeader("X-Access-Context") UUID context, @PathVariable UUID id, @RequestBody PersonRegistry.Update request) {
        return response(registry.update(OperationalAccess.Caller.from(user), context, id, request));
    }
    @PostMapping("/{id}/identity-verifications")
    ResponseEntity<PersonRegistry.Details> verifyIdentity(@AuthenticationPrincipal OidcUser user,
            @RequestHeader("X-Access-Context") UUID context, @PathVariable UUID id, @RequestBody PersonRegistry.Verify request) {
        return response(registry.verifyIdentity(OperationalAccess.Caller.from(user), context, id, request));
    }
    @GetMapping("/{id}/events")
    ResponseEntity<PersonRegistry.Page<PersonRegistry.EventView>> events(@AuthenticationPrincipal OidcUser user,
            @RequestHeader("X-Access-Context") UUID context, @PathVariable UUID id, @RequestParam(defaultValue = "0") int page) {
        return response(registry.events(OperationalAccess.Caller.from(user), context, id, page));
    }
    private <T> ResponseEntity<T> response(T body) { return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(body); }
}
