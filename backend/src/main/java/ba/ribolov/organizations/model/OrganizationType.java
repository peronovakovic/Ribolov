package ba.ribolov.organizations.model;

public enum OrganizationType {
    MINISTRY, FEDERATION, ASSOCIATION;

    /** A federation belongs to a ministry; an association to a federation or, where there is none, directly to a ministry. */
    public boolean acceptsParent(OrganizationType parent) {
        return (this == FEDERATION && parent == MINISTRY)
                || (this == ASSOCIATION && (parent == FEDERATION || parent == MINISTRY));
    }
}
