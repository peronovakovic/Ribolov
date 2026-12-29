package ba.ribolov.inbox.internal;

import ba.ribolov.access.api.PortalAccounts;
import jakarta.persistence.EntityNotFoundException;
import java.util.List;
import java.util.UUID;
import org.springframework.http.*;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.core.oidc.user.OidcUser;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/portal/notifications")
class PortalNotificationController {
    private final AnglerInbox inbox;
    PortalNotificationController(AnglerInbox inbox) { this.inbox = inbox; }

    record Selection(List<UUID> ids) {}

    @GetMapping
    ResponseEntity<AnglerInbox.Overview> overview(@AuthenticationPrincipal OidcUser user,
                                                 @RequestHeader("X-Access-Context") UUID context) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(inbox.overview(PortalAccounts.Caller.from(user), context));
    }

    @PostMapping("/read")
    ResponseEntity<AnglerInbox.Overview> read(@AuthenticationPrincipal OidcUser user,
            @RequestHeader("X-Access-Context") UUID context, @RequestBody Selection selection) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(inbox.read(PortalAccounts.Caller.from(user), context, selection.ids()));
    }

    @ExceptionHandler(EntityNotFoundException.class)
    ResponseEntity<ProblemDetail> missing() { return problem(HttpStatus.NOT_FOUND, "Obavještenje nije dostupno."); }
    @ExceptionHandler(AccessDeniedException.class)
    ResponseEntity<ProblemDetail> denied() { return problem(HttpStatus.FORBIDDEN, "Odaberite vlastitu ulogu ribolovca."); }
    @ExceptionHandler(IllegalArgumentException.class)
    ResponseEntity<ProblemDetail> invalid() { return problem(HttpStatus.BAD_REQUEST, "Izaberite obavještenja."); }

    private ResponseEntity<ProblemDetail> problem(HttpStatus status, String detail) {
        return ResponseEntity.status(status).cacheControl(CacheControl.noStore()).body(ProblemDetail.forStatusAndDetail(status, detail));
    }
}
