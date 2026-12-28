package ba.ribolov.organizations.api;

import ba.ribolov.organizations.model.*;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

public interface OrganizationManagement {
    /** {@code emblemUpdatedAt} is when the emblem was last set, or null when the organization has none. */
    record View(UUID id, Long version, String name, OrganizationType type, OrganizationStatus status,
                String contactEmail, String contactPhone, ParentView parent, Instant emblemUpdatedAt,
                String paymentInstructions) {}
    record ParentView(UUID id, String name) {}
    record HistoryView(UUID id, ParentView parent, Instant validFrom, Instant validUntil) {}
    record Page(List<View> items, int page, boolean hasNext) {}
    record Create(String name, OrganizationType type, String contactEmail, String contactPhone, UUID parentId) {}
    /** {@code paymentInstructions} belong to associations only; null removes them. */
    record Update(Long version, String name, String contactEmail, String contactPhone, String paymentInstructions) {}
    record ChangeParent(Long version, UUID parentId, Instant effectiveFrom) {}
    /** A PNG, JPEG or WebP image of at most 256 KB; null removes the emblem. */
    record ChangeEmblem(Long version, byte[] image) {}
    record Emblem(String contentType, byte[] content, Instant updatedAt) {}
    record Mutation(Organization organization, OrganizationAffiliation affiliation, View view) {}

    Page list(UUID organizationScope, String search, int page, Instant now);
    List<HistoryView> history(UUID id);
    Mutation create(Create request, Instant now);
    Mutation update(UUID id, Update request, Instant now);
    Mutation changeParent(UUID id, ChangeParent request, Instant now);
    Mutation changeEmblem(UUID id, ChangeEmblem request, Instant now);
    Optional<Emblem> emblem(UUID id);
    /** When the emblem of each of the organizations that have one was last set. */
    Map<UUID, Instant> emblemUpdates(Collection<UUID> ids);
}
