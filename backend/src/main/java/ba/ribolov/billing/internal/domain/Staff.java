package ba.ribolov.billing.internal.domain;

import ba.ribolov.access.api.Role;
import ba.ribolov.access.model.RoleAssignment;
import ba.ribolov.organizations.model.Organization;
import java.util.Objects;

/** Payments are recorded by association staff; reversals and decisions only by its administrator. */
final class Staff {
    private Staff() {}

    static RoleAssignment member(RoleAssignment assignment, Organization organization) {
        Objects.requireNonNull(assignment);
        if ((assignment.getRole() != Role.ASSOCIATION_ADMIN && assignment.getRole() != Role.OPERATOR)
                || assignment.getOrganization() == null || !assignment.getOrganization().getId().equals(organization.getId()))
            throw new IllegalArgumentException("Uplate vodi administrator ili operater udruženja kojem je članarina dugovana.");
        return assignment;
    }

    static RoleAssignment administrator(RoleAssignment assignment, Organization organization) {
        if (member(assignment, organization).getRole() != Role.ASSOCIATION_ADMIN)
            throw new IllegalArgumentException("Ovu odluku donosi administrator udruženja.");
        return assignment;
    }

    /** A reason is required, stripped of surrounding blanks and at most 1000 characters long. */
    static String reason(String reason) {
        if (reason == null || reason.isBlank() || reason.strip().length() > 1000)
            throw new IllegalArgumentException("Unesite razlog, najviše 1000 znakova.");
        return reason.strip();
    }
}
