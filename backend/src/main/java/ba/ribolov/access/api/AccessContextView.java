package ba.ribolov.access.api;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/** {@code areas} lists where a warden may work right now; it is empty for every other role. */
public record AccessContextView(UUID id, Role role, OrganizationView organization, Instant validFrom, Instant validUntil,
                                List<AreaView> areas) {
    /** {@code emblemUpdatedAt} is when the organization's emblem was last set, or null when it has none. */
    public record OrganizationView(UUID id, String name, Instant emblemUpdatedAt) {}
    /** {@code validUntil} is the earliest end of the authorization, the role and the jurisdiction. */
    public record AreaView(UUID id, String name, Instant validUntil) {}
}
