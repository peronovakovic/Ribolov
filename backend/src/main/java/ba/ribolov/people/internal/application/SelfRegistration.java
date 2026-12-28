package ba.ribolov.people.internal.application;

import ba.ribolov.access.api.PortalAccounts;
import ba.ribolov.people.model.IdentityStatus;
import ba.ribolov.people.model.Person;
import ba.ribolov.people.model.PersonAccount;
import jakarta.persistence.EntityManager;
import java.time.LocalDate;
import java.time.ZoneId;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * A signed-in person opens their own angler profile without an invitation. The data are their own statement: the person is
 * unverified and in no association's records until they send a request, and staff check the identity before approving it.
 * Whether an association already keeps somebody with the same data is never told to the caller; staff see it on the request.
 */
@Service
@Transactional
public class SelfRegistration {
    private static final ZoneId BUSINESS_ZONE = ZoneId.of("Europe/Sarajevo");

    /** The e-mail address is not part of the request; the one verified at sign-in is used. */
    public record Open(String firstName, String lastName, LocalDate birthDate, String residenceCountry, String phone) {}
    public record Profile(String firstName, String lastName, LocalDate birthDate, String residenceCountry, String email, String phone,
            IdentityStatus identityStatus) {}

    private final EntityManager em;
    private final PortalAccounts accounts;
    private final PersonRegistry registry;
    public SelfRegistration(EntityManager em, PortalAccounts accounts, PersonRegistry registry) {
        this.em = em; this.accounts = accounts; this.registry = registry;
    }

    public Profile open(PortalAccounts.Caller caller, Open request) {
        String email = accounts.requireSelfRegistration(caller);
        if (request.residenceCountry() == null || request.residenceCountry().isBlank())
            throw new IllegalArgumentException("Izaberite državu prebivališta.");
        var now = registry.now();
        var person = new Person(request.firstName(), request.lastName(), request.birthDate(), request.residenceCountry(), email,
                request.phone(), LocalDate.ofInstant(now, BUSINESS_ZONE));
        // Serializes simultaneous requests of the same identity, so the check below sees a profile opened by the other one.
        var angler = accounts.ensureAngler(caller, now);
        var links = em.createQuery("select a from PersonAccount a where a.user = :user", PersonAccount.class)
                .setParameter("user", angler.getUser()).getResultList();
        if (links.stream().anyMatch(link -> link.getEndedAt() == null)) throw new IllegalStateException("Vaš profil ribolovca već postoji.");
        if (!links.isEmpty())
            throw new IllegalStateException("Udruženje je prekinulo vezu vašeg naloga s evidencijom ribolovca. Za novo povezivanje javite se udruženju.");
        em.persist(person);
        em.flush();
        em.persist(new PersonAccount(person, angler.getUser(), now));
        em.flush();
        return new Profile(person.getFirstName(), person.getLastName(), person.getBirthDate(), person.getResidenceCountry(),
                person.getEmail(), person.getPhone(), person.getIdentityStatus());
    }
}