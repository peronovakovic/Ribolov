package ba.ribolov.journal.internal;

import ba.ribolov.access.api.PortalAccounts.Caller;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.core.oidc.user.OidcUser;
import org.springframework.web.bind.annotation.*;

@RestController
class RankingController {
    private final CatchRanking ranking;
    RankingController(CatchRanking ranking) { this.ranking = ranking; }

    @GetMapping("/api/v1/site/catch-ranking")
    ResponseEntity<CatchRanking.Board> list(@AuthenticationPrincipal OidcUser user,
            @RequestParam(defaultValue = "WEIGHT") CatchRanking.Metric metric,
            @RequestParam(required = false) String species, @RequestParam(required = false) String month,
            @RequestParam(defaultValue = "0") int page) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(ranking.list(Caller.from(user), metric, species, month, page));
    }

    @ExceptionHandler(IllegalArgumentException.class)
    ResponseEntity<ProblemDetail> invalid(IllegalArgumentException ex) {
        return ResponseEntity.badRequest().cacheControl(CacheControl.noStore())
                .body(ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST, ex.getMessage()));
    }
}
