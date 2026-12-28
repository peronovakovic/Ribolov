package ba.ribolov.waters.api;

import ba.ribolov.waters.model.AreaJurisdiction;
import ba.ribolov.waters.model.AreaGuide;
import ba.ribolov.waters.model.FishingArea;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

/** Mutations of areas and jurisdiction belong to this module; callers authorize and audit them. */
public interface AreaManagement {
    record OrganizationView(UUID id, String name) {}
    record JurisdictionView(UUID id, OrganizationView organization, Instant validFrom, Instant validUntil, String basis) {}
    /** {@code jurisdiction} is the period in effect, otherwise the next scheduled one, otherwise the last one. */
    record View(UUID id, Long version, String name, JurisdictionView jurisdiction) {}
    record Page(List<View> items, int page, boolean hasNext) {}
    record Create(String name) {}
    record Update(Long version, String name) {}
    record AssignJurisdiction(Long version, UUID organizationId, Instant effectiveFrom, Instant validUntil, String basis) {}
    record Mutation(FishingArea area, AreaJurisdiction jurisdiction, View view) {}
    record Guide(Long version, String title, AreaGuide.Kind kind, Double latitude, Double longitude,
                 String directions, String rules, boolean published) {}
    record GuideChange(AreaJurisdiction jurisdiction, Guide guide) {}
    Guide guide(UUID scope, UUID jurisdiction, Instant now);
    GuideChange saveGuide(UUID scope, UUID jurisdiction, Guide request, Instant now);

    /** A non-null scope limits the result to areas and periods of that association. */
    Page list(UUID organizationScope, String search, int page, Instant now);
    List<JurisdictionView> history(UUID areaId, UUID organizationScope);
    Mutation create(Create request, Instant now);
    Mutation update(UUID id, Update request, Instant now);
    Mutation assignJurisdiction(UUID id, AssignJurisdiction request, Instant now);
}
