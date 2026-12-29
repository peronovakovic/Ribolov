package ba.ribolov.site.internal;

import ba.ribolov.access.api.PortalAccounts.Caller;
import java.util.List;
import java.util.UUID;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.core.oidc.user.OidcUser;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/portal/favorite-waters")
class FavoriteWatersController {
    private final FavoriteWaters favorites;
    private final PublicWaters waters;

    FavoriteWatersController(FavoriteWaters favorites, PublicWaters waters) {
        this.favorites = favorites;
        this.waters = waters;
    }

    @GetMapping
    ResponseEntity<List<UUID>> list(@AuthenticationPrincipal OidcUser user, @RequestHeader("X-Access-Context") UUID context) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(favorites.list(Caller.from(user), context));
    }

    @PutMapping("/{id}")
    ResponseEntity<Void> add(@AuthenticationPrincipal OidcUser user, @RequestHeader("X-Access-Context") UUID context,
                             @PathVariable UUID id) {
        // Public and personal data have different database identities. Keep their transactions separate.
        var water = waters.location(id);
        var caller = Caller.from(user);
        try {
            favorites.add(caller, context, water);
        } catch (DataIntegrityViolationException conflict) {
            // Two tabs can save the same area at the same time.
            if (!favorites.list(caller, context).contains(id)) throw conflict;
        }
        return ResponseEntity.noContent().cacheControl(CacheControl.noStore()).build();
    }

    @DeleteMapping("/{id}")
    ResponseEntity<Void> remove(@AuthenticationPrincipal OidcUser user, @RequestHeader("X-Access-Context") UUID context,
                                @PathVariable UUID id) {
        favorites.remove(Caller.from(user), context, id);
        return ResponseEntity.noContent().cacheControl(CacheControl.noStore()).build();
    }
}
