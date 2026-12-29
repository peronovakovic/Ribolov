package ba.ribolov.access.api;

import ba.ribolov.access.model.RoleAssignment;
import java.time.Instant;
import java.util.UUID;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.oauth2.core.oidc.user.OidcUser;

/**
 * For a signed-in person who acts for themselves and has not selected a role, for example the
 * recipient of a one-time link. Local accounts and the angler role stay owned by this module.
 */
public interface PortalAccounts {
    /** Claims of the verified OIDC ID token; userinfo and request data are never used for identity. */
    record Caller(String issuer, String subject, String email, boolean emailVerified, String displayName) {
        public static Caller from(OidcUser user) {
            if (user == null || user.getIdToken() == null) throw new AccessDeniedException("Prijava je potrebna.");
            var token = user.getIdToken();
            return new Caller(token.getIssuer() == null ? null : token.getIssuer().toString(), token.getSubject(),
                    token.getEmail(), Boolean.TRUE.equals(token.getEmailVerified()), token.getFullName());
        }
    }

    /**
     * Requires a verified e-mail address and binds the current transaction to this identity for
     * row-level security. The calling use case adds its own proof, such as a code sent to that address.
     *
     * @return the verified address in normalized form
     */
    String requireVerified(Caller caller);

    /**
     * As {@link #requireVerified}, for a person who opens their own angler profile without an invitation: row policies then
     * let this transaction add the caller's account, angler role and one person with the verified address, nothing else.
     *
     * @return the verified address in normalized form
     */
    String requireSelfRegistration(Caller caller);

    /**
     * Finds or creates the caller's own local account and makes sure it holds the angler role.
     * Call after {@link #requireVerified} or {@link #requireSelfRegistration}; the calling use case decides when a person may get an account.
     *
     * @return the caller's angler assignment, for JPA relations to the account
     * @throws AccessDeniedException when the local account was deactivated; it is never reactivated here
     */
    RoleAssignment ensureAngler(Caller caller, Instant now);

    /**
     * Requires the caller's own angler role in effect, chosen as {@code contextId}, and binds the current transaction to
     * it for row-level security, apart from every role in an association: an angler acting for themselves reads only
     * their own records. The check is repeated on every call.
     *
     * @return the angler assignment, whose user is the caller's local account
     */
    RoleAssignment requireAngler(Caller caller, UUID contextId);

    /**
     * Binds the current read-only transaction to the caller's identity, with no role selected, for the public web site of
     * associations: row policies then show what any signed-in user may see of an active association and nothing else.
     *
     * A deactivated local account is bound as well, but the row policies show it nothing.
     *
     * @throws AccessDeniedException without a verified identity
     */
    void requireSiteReader(Caller caller);
}
