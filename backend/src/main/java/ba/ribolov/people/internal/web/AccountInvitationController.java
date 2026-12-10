package ba.ribolov.people.internal.web;

import ba.ribolov.access.api.PortalAccounts;
import ba.ribolov.people.internal.application.AccountLinking;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.core.oidc.user.OidcUser;
import org.springframework.web.bind.annotation.*;

/** For the invited person. The link travels in the request body, never in a URL that servers would log. */
@RestController
@RequestMapping("/api/v1/account-invitations")
class AccountInvitationController {
    private final AccountLinking linking;
    AccountInvitationController(AccountLinking linking) { this.linking = linking; }
    record TokenRequest(String token) {}
    record AcceptRequest(String token, String code) {}

    @PostMapping("/preview")
    ResponseEntity<AccountLinking.Preview> preview(@AuthenticationPrincipal OidcUser user, @RequestBody TokenRequest request) {
        return response(linking.preview(PortalAccounts.Caller.from(user), request.token()));
    }
    @PostMapping("/code")
    ResponseEntity<AccountLinking.CodeSent> code(@AuthenticationPrincipal OidcUser user, @RequestBody TokenRequest request) {
        return response(linking.sendCode(PortalAccounts.Caller.from(user), request.token()));
    }
    @PostMapping("/accept")
    ResponseEntity<AccountLinking.Linked> accept(@AuthenticationPrincipal OidcUser user, @RequestBody AcceptRequest request) {
        return response(linking.accept(PortalAccounts.Caller.from(user), request.token(), request.code()));
    }
    private <T> ResponseEntity<T> response(T body) { return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(body); }
}
