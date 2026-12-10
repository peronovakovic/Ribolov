package ba.ribolov.membership.internal.web;

import ba.ribolov.access.api.OperationalAccess;
import ba.ribolov.membership.internal.application.MembershipCatalog;
import java.util.List;
import java.util.UUID;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.core.oidc.user.OidcUser;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/membership-categories")
class MembershipCategoryController {
    private final MembershipCatalog catalog;
    MembershipCategoryController(MembershipCatalog catalog) { this.catalog = catalog; }

    @GetMapping
    ResponseEntity<List<MembershipCatalog.CategoryView>> list(@AuthenticationPrincipal OidcUser user,
            @RequestHeader("X-Access-Context") UUID context) {
        return response(catalog.list(OperationalAccess.Caller.from(user), context));
    }
    @PostMapping
    ResponseEntity<MembershipCatalog.CategoryView> create(@AuthenticationPrincipal OidcUser user,
            @RequestHeader("X-Access-Context") UUID context, @RequestBody MembershipCatalog.CreateCategory request) {
        return ResponseEntity.status(201).cacheControl(CacheControl.noStore())
                .body(catalog.create(OperationalAccess.Caller.from(user), context, request));
    }
    @PostMapping("/{id}/retire")
    ResponseEntity<MembershipCatalog.CategoryView> retire(@AuthenticationPrincipal OidcUser user,
            @RequestHeader("X-Access-Context") UUID context, @PathVariable UUID id, @RequestBody MembershipCatalog.Retire request) {
        return response(catalog.retire(OperationalAccess.Caller.from(user), context, id, request));
    }
    @PutMapping("/{id}/exemption")
    ResponseEntity<MembershipCatalog.CategoryView> setExemption(@AuthenticationPrincipal OidcUser user,
            @RequestHeader("X-Access-Context") UUID context, @PathVariable UUID id, @RequestBody MembershipCatalog.SetExemption request) {
        return response(catalog.setExemption(OperationalAccess.Caller.from(user), context, id, request));
    }
    @PostMapping("/{id}/fees")
    ResponseEntity<MembershipCatalog.CategoryView> setFee(@AuthenticationPrincipal OidcUser user,
            @RequestHeader("X-Access-Context") UUID context, @PathVariable UUID id, @RequestBody MembershipCatalog.SetFee request) {
        return ResponseEntity.status(201).cacheControl(CacheControl.noStore())
                .body(catalog.setFee(OperationalAccess.Caller.from(user), context, id, request));
    }
    @PutMapping("/{id}/fees/{feeId}")
    ResponseEntity<MembershipCatalog.CategoryView> correctFee(@AuthenticationPrincipal OidcUser user,
            @RequestHeader("X-Access-Context") UUID context, @PathVariable UUID id, @PathVariable UUID feeId,
            @RequestBody MembershipCatalog.CorrectFee request) {
        return response(catalog.correctFee(OperationalAccess.Caller.from(user), context, id, feeId, request));
    }
    private <T> ResponseEntity<T> response(T body) { return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(body); }
}