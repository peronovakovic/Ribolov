package ba.ribolov.rules.internal.web;

import ba.ribolov.access.api.OperationalAccess;
import ba.ribolov.rules.internal.application.FishingBanRegister;
import java.util.List;
import java.util.UUID;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.core.oidc.user.OidcUser;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/fishing-bans")
class FishingBanController {
    private final FishingBanRegister bans;
    FishingBanController(FishingBanRegister bans) { this.bans = bans; }

    @GetMapping
    ResponseEntity<List<FishingBanRegister.BanView>> list(@AuthenticationPrincipal OidcUser user, @RequestHeader("X-Access-Context") UUID context) {
        return response(HttpStatus.OK, bans.list(OperationalAccess.Caller.from(user), context));
    }
    @GetMapping("/areas")
    ResponseEntity<List<FishingBanRegister.BanArea>> areas(@AuthenticationPrincipal OidcUser user, @RequestHeader("X-Access-Context") UUID context) {
        return response(HttpStatus.OK, bans.areas(OperationalAccess.Caller.from(user), context));
    }
    @PostMapping
    ResponseEntity<FishingBanRegister.BanView> publish(@AuthenticationPrincipal OidcUser user, @RequestHeader("X-Access-Context") UUID context,
            @RequestBody FishingBanRegister.Publish request) {
        return response(HttpStatus.CREATED, bans.publish(OperationalAccess.Caller.from(user), context, request));
    }
    @PostMapping("/{id}/lifting")
    ResponseEntity<FishingBanRegister.BanView> lift(@AuthenticationPrincipal OidcUser user, @RequestHeader("X-Access-Context") UUID context,
            @PathVariable UUID id, @RequestBody FishingBanRegister.Lift request) {
        return response(HttpStatus.OK, bans.lift(OperationalAccess.Caller.from(user), context, id, request));
    }
    private <T> ResponseEntity<T> response(HttpStatus status, T body) {
        return ResponseEntity.status(status).cacheControl(CacheControl.noStore()).body(body);
    }
}
