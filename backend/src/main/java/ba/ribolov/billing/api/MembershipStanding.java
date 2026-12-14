package ba.ribolov.billing.api;

import ba.ribolov.organizations.model.Organization;
import ba.ribolov.people.model.Person;
import java.time.LocalDate;

/**
 * Whether a person is an active member of an association (chapter 2 of the specification): an approved membership
 * whose period covers the day, with the fee paid or the member exempted. Billing answers, because it knows both.
 */
public interface MembershipStanding {
    /**
     * True when active memberships cover every day from {@code firstDay} to the day before {@code endDay}, one after
     * the other without a gap (ODL-05).
     */
    boolean activeThroughout(Person person, Organization organization, LocalDate firstDay, LocalDate endDay);
}
