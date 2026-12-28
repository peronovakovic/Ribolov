package ba.ribolov.access.internal.territory;

import ba.ribolov.access.internal.administration.AdminCaller;
import ba.ribolov.access.internal.administration.AdminViews;
import ba.ribolov.waters.api.AreaManagement;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.core.oidc.user.OidcUser;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/admin")
public class TerritoryController {
    private final TerritoryService service;
    TerritoryController(TerritoryService service) { this.service = service; }
    record CreateArea(String name, String reason) {}
    record UpdateArea(Long version, String name, String reason) {}
    record AssignJurisdiction(Long version, UUID organizationId, Instant effectiveFrom, Instant validUntil, String basis, String reason) {}

    record EditGuide(AreaManagement.Guide guide, String reason) {}

    @GetMapping("/jurisdictions/{id}/guide")
    ResponseEntity<AreaManagement.Guide> guide(@AuthenticationPrincipal OidcUser user,
            @RequestHeader("X-Access-Context") UUID context, @PathVariable UUID id) {
        return response(service.guide(AdminCaller.from(user), context, id));
    }

    @PutMapping("/jurisdictions/{id}/guide")
    ResponseEntity<AreaManagement.Guide> saveGuide(@AuthenticationPrincipal OidcUser user,
            @RequestHeader("X-Access-Context") UUID context, @PathVariable UUID id, @RequestBody EditGuide request) {
        return response(service.saveGuide(AdminCaller.from(user), context, id, request.guide(), request.reason()));
    }

    record PublishEvent(AreaManagement.Notice notice, String reason) {}
    record WithdrawEvent(Long version, String reason) {}

    @GetMapping("/jurisdictions/{id}/events")
    ResponseEntity<AreaManagement.Schedule> schedule(@AuthenticationPrincipal OidcUser user,
            @RequestHeader("X-Access-Context") UUID context, @PathVariable UUID id) {
        return response(service.schedule(AdminCaller.from(user), context, id));
    }

    @PostMapping("/jurisdictions/{id}/events")
    ResponseEntity<AreaManagement.EventView> publishEvent(@AuthenticationPrincipal OidcUser user,
            @RequestHeader("X-Access-Context") UUID context, @PathVariable UUID id, @RequestBody PublishEvent request) {
        return response(service.publishEvent(AdminCaller.from(user), context, id, request.notice(), request.reason()));
    }

    @PostMapping("/jurisdictions/{id}/events/{eventId}/withdraw")
    ResponseEntity<AreaManagement.EventView> withdrawEvent(@AuthenticationPrincipal OidcUser user,
            @RequestHeader("X-Access-Context") UUID context, @PathVariable UUID id, @PathVariable UUID eventId,
            @RequestBody WithdrawEvent request) {
        return response(service.withdrawEvent(AdminCaller.from(user), context, id, eventId, request.version(), request.reason()));
    }

    @GetMapping("/areas")
    ResponseEntity<TerritoryService.AreaPage> areas(@AuthenticationPrincipal OidcUser user,
            @RequestHeader("X-Access-Context") UUID context, @RequestParam(defaultValue = "") String search,
            @RequestParam(defaultValue = "0") int page) {
        return response(service.areasWithWardens(AdminCaller.from(user), context, search, page));
    }
    @PostMapping("/areas")
    ResponseEntity<AreaManagement.View> createArea(@AuthenticationPrincipal OidcUser user,
            @RequestHeader("X-Access-Context") UUID context, @RequestBody CreateArea request) {
        return created(service.createArea(AdminCaller.from(user), context, new AreaManagement.Create(request.name()), request.reason()));
    }
    @PutMapping("/areas/{id}")
    ResponseEntity<AreaManagement.View> updateArea(@AuthenticationPrincipal OidcUser user,
            @RequestHeader("X-Access-Context") UUID context, @PathVariable UUID id, @RequestBody UpdateArea request) {
        return response(service.updateArea(AdminCaller.from(user), context, id,
                new AreaManagement.Update(request.version(), request.name()), request.reason()));
    }
    @GetMapping("/areas/{id}/jurisdictions")
    ResponseEntity<List<AreaManagement.JurisdictionView>> jurisdictions(@AuthenticationPrincipal OidcUser user,
            @RequestHeader("X-Access-Context") UUID context, @PathVariable UUID id) {
        return response(service.jurisdictions(AdminCaller.from(user), context, id));
    }
    @PostMapping("/areas/{id}/jurisdiction")
    ResponseEntity<AreaManagement.View> assignJurisdiction(@AuthenticationPrincipal OidcUser user,
            @RequestHeader("X-Access-Context") UUID context, @PathVariable UUID id, @RequestBody AssignJurisdiction request) {
        return response(service.assignJurisdiction(AdminCaller.from(user), context, id, new AreaManagement.AssignJurisdiction(
                request.version(), request.organizationId(), request.effectiveFrom(), request.validUntil(), request.basis()), request.reason()));
    }
    @GetMapping("/wardens")
    ResponseEntity<AdminViews.Page<AdminViews.Assignment>> wardens(@AuthenticationPrincipal OidcUser user,
            @RequestHeader("X-Access-Context") UUID context, @RequestParam(defaultValue = "0") int page) {
        return response(service.wardens(AdminCaller.from(user), context, page));
    }
    @GetMapping("/territories")
    ResponseEntity<AdminViews.Page<TerritoryService.Authorization>> territories(@AuthenticationPrincipal OidcUser user,
            @RequestHeader("X-Access-Context") UUID context, @RequestParam(defaultValue = "0") int page) {
        return response(service.authorizations(AdminCaller.from(user), context, page));
    }
    @PostMapping("/territories")
    ResponseEntity<TerritoryService.Authorization> grant(@AuthenticationPrincipal OidcUser user,
            @RequestHeader("X-Access-Context") UUID context, @RequestBody TerritoryService.Grant request) {
        return created(service.grant(AdminCaller.from(user), context, request));
    }
    @PostMapping("/territories/{id}/revoke")
    ResponseEntity<TerritoryService.Authorization> revoke(@AuthenticationPrincipal OidcUser user,
            @RequestHeader("X-Access-Context") UUID context, @PathVariable UUID id, @RequestBody AdminViews.Revoke request) {
        return response(service.revoke(AdminCaller.from(user), context, id, request));
    }
    private <T> ResponseEntity<T> response(T body) { return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(body); }
    private <T> ResponseEntity<T> created(T body) { return ResponseEntity.status(201).cacheControl(CacheControl.noStore()).body(body); }
}
