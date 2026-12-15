package ba.ribolov.access.api;

import ba.ribolov.access.model.RoleAssignment;
import ba.ribolov.access.model.TerritorialAuthorization;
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
    record Caller(String issuer, String subject) {
        public static Caller from(OidcUser user) {
            if (user == null || user.getIdToken() == null) throw new AccessDeniedException("Prijava je potrebna.");
            var token = user.getIdToken();
            return new Caller(token.getIssuer() == null ? null : token.getIssuer().toString(), token.getSubject());
        }
    }

    /**
     * Requires the caller's own active assignment in an association with one of the allowed roles.
     * The check is repeated on every call and binds the current transaction to that assignment for
     * row-level security.
     *
     * @return the assignment, for JPA relations to the acting user, role and association
     */
    RoleAssignment require(Caller caller, UUID contextId, Set<Role> allowedRoles);

    /**
     * The assignment as {@link #require} gives it, with the areas where it may work right now: for a warden the areas of
     * its territorial authorizations while its association manages them, for every other role none.
     */
    record Scope(RoleAssignment assignment, Set<UUID> areaIds) {}

    /** Like {@link #require}, and also returns where the assignment may work right now. */
    Scope requireScope(Caller caller, UUID contextId, Set<Role> allowedRoles);

    /**
     * The authorization that lets a warden assignment, returned by this interface in the same transaction, work in the
     * area right now, for a record that must name it.
     *
     * @throws AccessDeniedException when the area is not assigned to the warden now
     */
    TerritorialAuthorization requireArea(Scope scope, UUID areaId);
}
