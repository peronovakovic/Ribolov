package ba.ribolov.permits.internal.web;

import ba.ribolov.access.api.OperationalAccess;
import ba.ribolov.permits.internal.application.PermitCatalog;
import java.util.List;
import java.util.UUID;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.core.oidc.user.OidcUser;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/permit-products")
class PermitProductController {
    private final PermitCatalog catalog;
    PermitProductController(PermitCatalog catalog) { this.catalog = catalog; }

    @GetMapping
    ResponseEntity<List<PermitCatalog.ProductView>> list(@AuthenticationPrincipal OidcUser user, @RequestHeader("X-Access-Context") UUID context) {
        return response(HttpStatus.OK, catalog.list(OperationalAccess.Caller.from(user), context));
    }
    @GetMapping("/areas")
    ResponseEntity<List<PermitCatalog.CoverageArea>> areas(@AuthenticationPrincipal OidcUser user, @RequestHeader("X-Access-Context") UUID context) {
        return response(HttpStatus.OK, catalog.areas(OperationalAccess.Caller.from(user), context));
    }
    @PostMapping
    ResponseEntity<PermitCatalog.ProductView> create(@AuthenticationPrincipal OidcUser user, @RequestHeader("X-Access-Context") UUID context,
            @RequestBody PermitCatalog.Draft request) {
        return response(HttpStatus.CREATED, catalog.create(OperationalAccess.Caller.from(user), context, request));
    }
    @GetMapping("/{id}")
    ResponseEntity<PermitCatalog.ProductView> get(@AuthenticationPrincipal OidcUser user, @RequestHeader("X-Access-Context") UUID context,
            @PathVariable UUID id) {
        return response(HttpStatus.OK, catalog.get(OperationalAccess.Caller.from(user), context, id));
    }
    @PostMapping("/{id}/draft")
    ResponseEntity<PermitCatalog.ProductView> newDraft(@AuthenticationPrincipal OidcUser user, @RequestHeader("X-Access-Context") UUID context,
            @PathVariable UUID id) {
        return response(HttpStatus.CREATED, catalog.newDraft(OperationalAccess.Caller.from(user), context, id));
    }
    @PutMapping("/{id}/draft")
    ResponseEntity<PermitCatalog.ProductView> saveDraft(@AuthenticationPrincipal OidcUser user, @RequestHeader("X-Access-Context") UUID context,
            @PathVariable UUID id, @RequestBody PermitCatalog.Draft request) {
        return response(HttpStatus.OK, catalog.saveDraft(OperationalAccess.Caller.from(user), context, id, request));
    }
    @PostMapping("/{id}/draft/publication")
    ResponseEntity<PermitCatalog.ProductView> publish(@AuthenticationPrincipal OidcUser user, @RequestHeader("X-Access-Context") UUID context,
            @PathVariable UUID id, @RequestBody PermitCatalog.Confirm request) {
        return response(HttpStatus.OK, catalog.publish(OperationalAccess.Caller.from(user), context, id, request));
    }
    @PostMapping("/{id}/retire")
    ResponseEntity<PermitCatalog.ProductView> retire(@AuthenticationPrincipal OidcUser user, @RequestHeader("X-Access-Context") UUID context,
            @PathVariable UUID id, @RequestBody PermitCatalog.Confirm request) {
        return response(HttpStatus.OK, catalog.retire(OperationalAccess.Caller.from(user), context, id, request));
    }
    private <T> ResponseEntity<T> response(HttpStatus status, T body) {
        return ResponseEntity.status(status).cacheControl(CacheControl.noStore()).body(body);
    }
}
