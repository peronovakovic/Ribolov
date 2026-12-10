package ba.ribolov.membership.model;

import ba.ribolov.access.api.Role;
import ba.ribolov.access.model.RoleAssignment;
import ba.ribolov.organizations.model.OrganizationType;
import java.util.Objects;

/** Membership records are kept by association staff; the price list only by the administrator. */
final class Staff {
    private Staff() {}

    static RoleAssignment member(RoleAssignment assignment) {
        Objects.requireNonNull(assignment);
        var organization = assignment.getOrganization();
        if ((assignment.getRole() != Role.ASSOCIATION_ADMIN && assignment.getRole() != Role.OPERATOR)
                || organization == null || organization.getType() != OrganizationType.ASSOCIATION)
            throw new IllegalArgumentException("Članstvo vodi administrator ili operater udruženja.");
        return assignment;
    }

    static RoleAssignment administrator(RoleAssignment assignment) {
        if (member(assignment).getRole() != Role.ASSOCIATION_ADMIN)
            throw new IllegalArgumentException("Kategorije i cjenovnik uređuje administrator udruženja.");
        return assignment;
    }
}