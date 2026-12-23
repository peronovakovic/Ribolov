package ba.ribolov.profile.internal;

import ba.ribolov.access.api.OwnAccounts;
import ba.ribolov.access.api.PortalAccounts;
import ba.ribolov.membership.model.MembershipStatus;
import ba.ribolov.people.model.PersonAccount;
import jakarta.persistence.EntityManager;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.Base64;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * The personal profile: the photo, the name and the associations whose member the user is today. A user whose account
 * represents no person, or whose person is a member of none, is a guest. The name and the memberships are kept by the
 * associations; the user changes only their photo here.
 */
@Service
@Transactional(readOnly = true)
public class OwnProfile {
    static final ZoneId BUSINESS_ZONE = ZoneId.of("Europe/Sarajevo");

    public record Association(UUID id, String name) {}
    /** {@code memberOf} is empty for a guest; {@code photoUpdatedAt} is null while there is no photo. */
    public record Profile(String name, Instant photoUpdatedAt, List<Association> memberOf) {}
    /** {@code image} is the Base64 of the file; null removes the photo. */
    public record ChangePhoto(String image) {}

    private final EntityManager em;
    private final OwnAccounts accounts;
    private final PortalAccounts portal;
    private final Clock clock;
    public OwnProfile(EntityManager em, OwnAccounts accounts, PortalAccounts portal, Clock clock) {
        this.em = em; this.accounts = accounts; this.portal = portal; this.clock = clock;
    }

    /**
     * The associations whose member another user is today, for their public profile; the database shows them only for a
     * user shown on the web site by a post, comment or like, and an empty list otherwise (a guest).
     */
    @SuppressWarnings("unchecked")
    public List<Association> publicMemberships(PortalAccounts.Caller caller, UUID userId) {
        portal.requireSiteReader(caller);
        List<Object[]> rows = em.createNativeQuery("SELECT id, name FROM membership.public_memberships(?1)")
                .setParameter(1, userId).getResultList();
        return rows.stream().map(row -> new Association((UUID) row[0], (String) row[1])).toList();
    }

    public Profile profile(PortalAccounts.Caller caller) {
        var account = accounts.account(caller);
        var person = account.flatMap(user -> em.createQuery("select a from PersonAccount a join fetch a.person"
                        + " where a.user = :user and a.endedAt is null", PersonAccount.class)
                .setParameter("user", user).getResultStream().findFirst()).map(PersonAccount::getPerson);
        var today = LocalDate.now(clock.withZone(BUSINESS_ZONE));
        List<Association> memberOf = person.map(holder -> em.createQuery("select distinct m.organization.id, m.organization.name from Membership m"
                                + " where m.person = :person and m.status = :approved and m.startDate <= :today and m.endDate > :today"
                                + " order by m.organization.name", Object[].class)
                        .setParameter("person", holder).setParameter("approved", MembershipStatus.APPROVED).setParameter("today", today)
                        .getResultList().stream().map(row -> new Association((UUID) row[0], (String) row[1])).toList())
                .orElse(List.of());
        String name = person.map(holder -> holder.getFirstName() + " " + holder.getLastName())
                .or(() -> Optional.ofNullable(caller.displayName()).filter(value -> !value.isBlank()))
                .or(() -> account.map(user -> user.getDisplayName()))
                .or(() -> Optional.ofNullable(caller.email()))
                .orElse("Korisnik");
        var photo = account.isPresent() ? accounts.photo(caller).map(OwnAccounts.Photo::updatedAt).orElse(null) : null;
        return new Profile(name, photo, memberOf);
    }

    public Optional<OwnAccounts.Photo> photo(PortalAccounts.Caller caller) { return accounts.photo(caller); }

    @Transactional
    public Profile changePhoto(PortalAccounts.Caller caller, ChangePhoto request) {
        byte[] image = null;
        if (request != null && request.image() != null) {
            try { image = Base64.getDecoder().decode(request.image()); }
            catch (IllegalArgumentException error) { throw new IllegalArgumentException("Slika nije ispravno poslana."); }
        }
        accounts.changePhoto(caller, image, clock.instant());
        return profile(caller);
    }
}
