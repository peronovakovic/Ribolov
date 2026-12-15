package ba.ribolov.fieldwork.internal.web;

import ba.ribolov.access.api.OperationalAccess;
import ba.ribolov.fieldwork.internal.application.InspectionRegister;
import ba.ribolov.fieldwork.internal.application.InspectionRegister.InspectionView;
import ba.ribolov.fieldwork.internal.domain.Inspection.Finding;
import java.util.UUID;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.core.oidc.user.OidcUser;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/inspections")
class InspectionController {
    private final InspectionRegister inspections;
    InspectionController(InspectionRegister inspections) { this.inspections = inspections; }

    @GetMapping
    ResponseEntity<InspectionRegister.Page<InspectionView>> list(@AuthenticationPrincipal OidcUser user,
            @RequestHeader("X-Access-Context") UUID context, @RequestParam(required = false) Finding finding, @RequestParam(defaultValue = "0") int page) {
        return response(HttpStatus.OK, inspections.list(OperationalAccess.Caller.from(user), context, finding, page));
    }
    /** 201 for a new inspection, 200 when the same one had already been saved. */
    @PostMapping
    ResponseEntity<InspectionView> save(@AuthenticationPrincipal OidcUser user, @RequestHeader("X-Access-Context") UUID context,
            @RequestBody InspectionRegister.Save request) {
        return saved(inspections.save(OperationalAccess.Caller.from(user), context, request));
    }
    @PostMapping("/{id}/supplements")
    ResponseEntity<InspectionView> supplement(@AuthenticationPrincipal OidcUser user, @RequestHeader("X-Access-Context") UUID context,
            @PathVariable UUID id, @RequestBody InspectionRegister.Supplement request) {
        return saved(inspections.supplement(OperationalAccess.Caller.from(user), context, id, request));
    }
    private ResponseEntity<InspectionView> saved(InspectionRegister.Saved saved) {
        return response(saved.created() ? HttpStatus.CREATED : HttpStatus.OK, saved.inspection());
    }
    private <T> ResponseEntity<T> response(HttpStatus status, T body) {
        return ResponseEntity.status(status).cacheControl(CacheControl.noStore()).body(body);
    }
}
