package ba.ribolov.people.api;

import ba.ribolov.access.model.RoleAssignment;
import ba.ribolov.organizations.model.Organization;
import ba.ribolov.people.model.Person;
import java.time.Instant;

/** A person with their own profile turns to an association, which from then on keeps them in its records. */
public interface PersonIntroductions {
    /**
     * Makes sure that the association keeps the person; an existing registration stays as it is. Runs in the transaction of
     * the calling use case, which has checked that the angler role belongs to the account of this person.
     */
    void introduce(RoleAssignment angler, Person person, Organization association, Instant now);
}
