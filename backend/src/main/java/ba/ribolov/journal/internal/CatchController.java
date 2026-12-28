package ba.ribolov.journal.internal;

import ba.ribolov.access.api.PortalAccounts.Caller;
import jakarta.persistence.EntityNotFoundException;
import jakarta.persistence.OptimisticLockException;
import java.util.Map;
import java.util.UUID;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.http.*;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.core.oidc.user.OidcUser;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/portal/catches")
class CatchController {
    private final CatchJournal journal;
    CatchController(CatchJournal journal) { this.journal = journal; }

    @GetMapping
    ResponseEntity<CatchJournal.Overview> overview(@AuthenticationPrincipal OidcUser user,
            @RequestHeader("X-Access-Context") UUID context, @RequestParam(required = false) Integer year,
            @RequestParam(defaultValue = "0") int page) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(journal.overview(Caller.from(user), context, year, page));
    }

    @GetMapping("/{id}/photos/{photo}")
    ResponseEntity<byte[]> photo(@AuthenticationPrincipal OidcUser user, @RequestHeader("X-Access-Context") UUID context,
            @PathVariable UUID id, @PathVariable UUID photo) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).contentType(MediaType.IMAGE_JPEG)
                .body(journal.photo(Caller.from(user), context, id, photo));
    }

    @PostMapping
    ResponseEntity<CatchJournal.Item> create(@AuthenticationPrincipal OidcUser user,
            @RequestHeader("X-Access-Context") UUID context, @RequestBody CatchJournal.Input input) {
        return ResponseEntity.status(HttpStatus.CREATED).cacheControl(CacheControl.noStore())
                .body(journal.save(Caller.from(user), context, null, input));
    }

    @PutMapping("/{id}")
    ResponseEntity<CatchJournal.Item> edit(@AuthenticationPrincipal OidcUser user, @RequestHeader("X-Access-Context") UUID context,
            @PathVariable UUID id, @RequestBody CatchJournal.Input input) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(journal.save(Caller.from(user), context, id, input));
    }

    @PutMapping("/{id}/ranking")
    ResponseEntity<CatchJournal.Participation> participate(@AuthenticationPrincipal OidcUser user,
            @RequestHeader("X-Access-Context") UUID context, @PathVariable UUID id,
            @RequestBody CatchJournal.Participation input) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(journal.participate(Caller.from(user), context, id, input));
    }

    @DeleteMapping("/{id}")
    ResponseEntity<Map<String, UUID>> delete(@AuthenticationPrincipal OidcUser user, @RequestHeader("X-Access-Context") UUID context,
            @PathVariable UUID id, @RequestParam long version) {
        journal.delete(Caller.from(user), context, id, version);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(Map.of("id", id));
    }

    @ExceptionHandler(EntityNotFoundException.class)
    ResponseEntity<ProblemDetail> missing() { return problem(HttpStatus.NOT_FOUND, "Ulov ili fotografija nisu dostupni."); }
    @ExceptionHandler(AccessDeniedException.class)
    ResponseEntity<ProblemDetail> denied() { return problem(HttpStatus.FORBIDDEN, "Za dnevnik je potreban vlastiti aktivni profil ribolovca."); }
    @ExceptionHandler(IllegalArgumentException.class)
    ResponseEntity<ProblemDetail> invalid(IllegalArgumentException e) { return problem(HttpStatus.BAD_REQUEST, e.getMessage()); }
    @ExceptionHandler({OptimisticLockException.class, OptimisticLockingFailureException.class})
    ResponseEntity<ProblemDetail> conflict() { return problem(HttpStatus.CONFLICT, "Ulov je u međuvremenu izmijenjen. Osvježite dnevnik."); }

    private ResponseEntity<ProblemDetail> problem(HttpStatus status, String detail) {
        return ResponseEntity.status(status).cacheControl(CacheControl.noStore()).body(ProblemDetail.forStatusAndDetail(status, detail));
    }
}
