package ba.ribolov.access.api;

import ba.ribolov.access.model.RoleAssignment;
import java.time.Instant;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.oauth2.core.oidc.user.OidcUser;

/**
 * For a signed-in person who acts for themselves and has not selected a role, for example the
 * recipient of a one-time link. Local accounts and the angler role stay owned by this module.
 */
public interface PortalAccounts {
    /** Claims of the verified OIDC ID token; userinfo and request data are never used for identity. */
    record Caller(String issuer, String subject, String acr, Instant authenticatedAt,
                  String email, boolean emailVerified, String displayName) {
        public static Caller from(OidcUser user) {
            if (user == null || user.getIdToken() == null) throw new AccessDeniedException("Prijava je potrebna.");
            var token = user.getIdToken();
            return new Caller(token.getIssuer() == null ? null : token.getIssuer().toString(), token.getSubject(),
                    token.getClaimAsString("acr"), token.getAuthenticatedAt(), token.getEmail(),
                    Boolean.TRUE.equals(token.getEmailVerified()), token.getFullName());
        }
    }

    /**
     * Requires a login with the second factor repeated within the last five minutes and a verified
     * e-mail address, and binds the current transaction to this identity for row-level security.
     *
     * @return the verified address in normalized form
     */
    String requireVerified(Caller caller);

    /**
     * Finds or creates the caller's own local account and makes sure it holds the angler role.
     * Call after {@link #requireVerified}; the calling use case decides when a person may get an account.
     *
     * @return the caller's angler assignment, for JPA relations to the account
     * @throws AccessDeniedException when the local account was deactivated; it is never reactivated here
     */
    RoleAssignment ensureAngler(Caller caller, Instant now);
}
