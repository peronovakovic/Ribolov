package ba.ribolov.profile.internal;

import ba.ribolov.access.api.PortalAccounts;
import java.time.Duration;
import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.core.oidc.user.OidcUser;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

/** The signed-in user's own profile, without a selected role. */
@RestController
class ProfileController {
    private final OwnProfile profiles;
    ProfileController(OwnProfile profiles) { this.profiles = profiles; }

    @GetMapping("/api/v1/me/profile")
    ResponseEntity<OwnProfile.Profile> profile(@AuthenticationPrincipal OidcUser user) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(profiles.profile(PortalAccounts.Caller.from(user)));
    }

    /** The associations whose member a user shown on the web site is today; empty for a guest. */
    @GetMapping("/api/v1/profiles/{userId}/memberships")
    ResponseEntity<java.util.List<OwnProfile.Association>> memberships(@AuthenticationPrincipal OidcUser user,
            @org.springframework.web.bind.annotation.PathVariable java.util.UUID userId) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(profiles.publicMemberships(PortalAccounts.Caller.from(user), userId));
    }

    @PutMapping("/api/v1/me/photo")
    ResponseEntity<OwnProfile.Profile> changePhoto(@AuthenticationPrincipal OidcUser user, @RequestBody OwnProfile.ChangePhoto request) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(profiles.changePhoto(PortalAccounts.Caller.from(user), request));
    }

    /** The user's own photo, for an image element; the address changes with every new photo. */
    @GetMapping("/api/v1/me/photo")
    ResponseEntity<byte[]> photo(@AuthenticationPrincipal OidcUser user) {
        return profiles.photo(PortalAccounts.Caller.from(user))
                .map(photo -> ResponseEntity.ok()
                        .cacheControl(CacheControl.maxAge(Duration.ofDays(30)).cachePrivate())
                        .contentType(MediaType.parseMediaType(photo.contentType()))
                        .header("Content-Security-Policy", "default-src 'none'; sandbox")
                        .body(photo.content()))
                .orElseGet(() -> ResponseEntity.notFound().cacheControl(CacheControl.noStore()).build());
    }
}
