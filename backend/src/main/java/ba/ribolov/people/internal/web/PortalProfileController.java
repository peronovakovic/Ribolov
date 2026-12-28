package ba.ribolov.people.internal.web;

import ba.ribolov.access.api.PortalAccounts;
import ba.ribolov.people.internal.application.SelfRegistration;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.core.oidc.user.OidcUser;
import org.springframework.web.bind.annotation.*;

/** For a signed-in person without an angler profile; identity and address come from the ID token only. */
@RestController
@RequestMapping("/api/v1/portal/profile")
class PortalProfileController {
    private final SelfRegistration registration;
    PortalProfileController(SelfRegistration registration) { this.registration = registration; }

    @PostMapping
    ResponseEntity<SelfRegistration.Profile> open(@AuthenticationPrincipal OidcUser user, @RequestBody SelfRegistration.Open request) {
        return ResponseEntity.status(HttpStatus.CREATED).cacheControl(CacheControl.noStore())
                .body(registration.open(PortalAccounts.Caller.from(user), request));
    }
}