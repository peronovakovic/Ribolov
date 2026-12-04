package ba.ribolov.access.api;

import ba.ribolov.access.model.RoleAssignment;
import java.time.Instant;
import java.util.Set;
import java.util.UUID;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.oauth2.core.oidc.user.OidcUser;

/**
 * Entry point for modules that keep operational records of one association, such as people.
 * Administrative use cases of organizations and roles keep their own stricter checks.
 */
public interface OperationalAccess {
    /** Identity claims taken from the verified OIDC ID token, never from request headers or bodies. */
    record Caller(String issuer, String subject, String acr, Instant authenticatedAt) {
        public static Caller from(OidcUser user) {
            if (user == null || user.getIdToken() == null) throw new AccessDeniedException("Prijava je potrebna.");
            var token = user.getIdToken();
            return new Caller(token.getIssuer() == null ? null : token.getIssuer().toString(),
                    token.getSubject(), token.getClaimAsString("acr"), token.getAuthenticatedAt());
        }
    }

    /**
     * Requires the caller's own active assignment in an association with one of the allowed roles
     * and a session authenticated with the second factor. The check is repeated on every call and
     * binds the current transaction to that assignment for row-level security.
     *
     * @return the assignment, for JPA relations to the acting user, role and association
     */
    RoleAssignment require(Caller caller, UUID contextId, Set<Role> allowedRoles);
}
