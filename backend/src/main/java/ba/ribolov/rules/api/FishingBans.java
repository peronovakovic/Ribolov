package ba.ribolov.rules.api;

import ba.ribolov.waters.model.FishingArea;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.UUID;

/**
 * Full fishing bans that block new permit sales (POD-06, ODL-07). Runs in the caller's transaction, after the caller
 * has checked the acting role; row policies then limit the bans to those of the acting association, which are the only
 * ones in effect in the areas it manages.
 */
public interface FishingBans {
    /** A ban in effect from {@code from} until {@code until}; {@code until} is null while it lasts until further notice. */
    record Blocking(UUID id, UUID areaId, String areaName, Instant from, Instant until, String reason) {}

    /** Bans in effect at some moment of [{@code from}, {@code until}) in any of the areas; a null {@code until} is open-ended. */
    List<Blocking> blocking(Collection<FishingArea> areas, Instant from, Instant until);
}
