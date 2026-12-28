package ba.ribolov.site.internal;

import ba.ribolov.access.api.PortalAccounts;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.core.oidc.user.OidcUser;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** The web site of associations for every signed-in user, without a selected role; it only reads. */
@RestController
class SiteController {
    private final AssociationSite site;
    private final FishingCalendar calendar;
    SiteController(AssociationSite site, FishingCalendar calendar) { this.site = site; this.calendar = calendar; }

    @GetMapping("/api/v1/site/calendar")
    ResponseEntity<FishingCalendar.Month> calendar(@AuthenticationPrincipal OidcUser user,
            @RequestParam(required = false) String month) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(calendar.calendar(PortalAccounts.Caller.from(user), month));
    }

    @GetMapping("/api/v1/site/associations")
    ResponseEntity<List<AssociationSite.Association>> associations(@AuthenticationPrincipal OidcUser user,
            @RequestParam(required = false) String search) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(site.associations(PortalAccounts.Caller.from(user), search));
    }

    @GetMapping("/api/v1/site/associations/{id}")
    ResponseEntity<AssociationSite.Site> association(@AuthenticationPrincipal OidcUser user, @PathVariable UUID id) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(site.site(PortalAccounts.Caller.from(user), id));
    }

    /** The association's emblem, for an image element; the address changes with every new emblem. */
    @GetMapping("/api/v1/site/associations/{id}/emblem")
    ResponseEntity<byte[]> emblem(@AuthenticationPrincipal OidcUser user, @PathVariable UUID id) {
        return site.emblem(PortalAccounts.Caller.from(user), id)
                .map(emblem -> ResponseEntity.ok()
                        .cacheControl(CacheControl.maxAge(Duration.ofDays(30)).cachePrivate())
                        .contentType(MediaType.parseMediaType(emblem.contentType()))
                        .header("Content-Security-Policy", "default-src 'none'; sandbox")
                        .body(emblem.content()))
                .orElseGet(() -> ResponseEntity.notFound().cacheControl(CacheControl.noStore()).build());
    }
}
