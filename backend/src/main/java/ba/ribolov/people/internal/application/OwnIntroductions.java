package ba.ribolov.people.internal.application;

import ba.ribolov.access.model.RoleAssignment;
import ba.ribolov.organizations.model.Organization;
import ba.ribolov.people.api.PersonIntroductions;
import ba.ribolov.people.internal.domain.PersonEvent;
import ba.ribolov.people.model.Person;
import ba.ribolov.people.model.PersonRegistration;
import jakarta.persistence.EntityManager;
import java.time.Instant;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Service
class OwnIntroductions implements PersonIntroductions {
    private final EntityManager em;
    OwnIntroductions(EntityManager em) { this.em = em; }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public void introduce(RoleAssignment angler, Person person, Organization association, Instant now) {
        long kept = em.createQuery("select count(g) from PersonRegistration g where g.person = :person and g.organization = :association", Long.class)
                .setParameter("person", person).setParameter("association", association).getSingleResult();
        if (kept > 0) return;
        var registration = PersonRegistration.byPerson(person, angler, association, now);
        em.persist(registration);
        // The row policy of the event looks for the registration.
        em.flush();
        em.persist(PersonEvent.selfRegistered(registration));
        em.flush();
    }
}
