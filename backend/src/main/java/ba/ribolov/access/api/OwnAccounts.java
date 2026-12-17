package ba.ribolov.access.api;

import ba.ribolov.access.model.ApplicationUser;
import java.time.Instant;
import java.util.Optional;
import org.springframework.security.access.AccessDeniedException;

/**
 * The signed-in user's own account, for their personal profile: apart from every role, it is read and changed with the
 * caller's identity alone. Every call binds the current transaction to that identity for row-level security.
 */
public interface OwnAccounts {
    record Photo(String contentType, byte[] content, Instant updatedAt) {}

    /**
     * @return the caller's own active local account; empty while they have none or it was deactivated
     * @throws AccessDeniedException without a verified identity
     */
    Optional<ApplicationUser> account(PortalAccounts.Caller caller);

    /**
     * The caller's own active local account, created with no role when they have none yet, for a record that must name
     * its author.
     *
     * @throws AccessDeniedException when the caller's local account was deactivated
     */
    ApplicationUser ensureAccount(PortalAccounts.Caller caller);

    Optional<Photo> photo(PortalAccounts.Caller caller);

    /**
     * When the photos of the given users changed last, for those whose photo the current transaction may read; the
     * row policies decide, for instance the authors of shown posts while reading the web site.
     */
    java.util.Map<java.util.UUID, Instant> photoUpdates(java.util.Collection<java.util.UUID> users);

    /** The photo of a user, when the current transaction may read it. */
    Optional<Photo> photoOf(java.util.UUID user);

    /**
     * Sets the caller's photo, a PNG, JPEG or WebP image of at most 256 KB, or removes it when {@code image} is null.
     * A caller without a local account gets one, with no role.
     *
     * @return when the photo was set, or null when it was removed
     * @throws AccessDeniedException when the caller's local account was deactivated
     */
    Instant changePhoto(PortalAccounts.Caller caller, byte[] image, Instant now);
}
