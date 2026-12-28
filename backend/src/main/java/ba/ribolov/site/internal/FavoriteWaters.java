package ba.ribolov.site.internal;

import ba.ribolov.access.api.PortalAccounts;
import ba.ribolov.access.api.PortalAccounts.Caller;
import ba.ribolov.people.model.PersonAccount;
import ba.ribolov.waters.model.FishingArea;
import jakarta.persistence.EntityManager;
import java.time.Clock;
import java.util.List;
import java.util.UUID;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Personal preferences only. Public guide details, bans and measurements are always read afresh. */
@Service
@Transactional
class FavoriteWaters {
    private final PortalAccounts accounts;
    private final EntityManager em;
    private final Clock clock;

    FavoriteWaters(PortalAccounts accounts, EntityManager em, Clock clock) {
        this.accounts = accounts;
        this.em = em;
        this.clock = clock;
    }

    private PersonAccount owner(Caller caller, UUID context) {
        var role = accounts.requireAngler(caller, context);
        return em.createQuery("select a from PersonAccount a where a.user = :user and a.endedAt is null", PersonAccount.class)
                .setParameter("user", role.getUser()).getResultStream().findFirst()
                .orElseThrow(() -> new AccessDeniedException("Profil ribolovca nije povezan."));
    }

    @Transactional(readOnly = true)
    public List<UUID> list(Caller caller, UUID context) {
        return em.createQuery("""
                select f.area.id from FavoriteWater f where f.account = :owner order by f.savedAt desc, f.id
                """, UUID.class).setParameter("owner", owner(caller, context)).getResultList();
    }

    public void add(Caller caller, UUID context, PublicWaters.Water published) {
        var account = owner(caller, context);
        var area = em.getReference(FishingArea.class, published.id());
        if (em.createQuery("select f.id from FavoriteWater f where f.account = :owner and f.area = :area", UUID.class)
                .setParameter("owner", account).setParameter("area", area).getResultList().isEmpty()) {
            // Let the transaction manager translate a concurrent unique-key conflict on commit.
            em.persist(new FavoriteWater(account, area, clock.instant()));
        }
    }

    public void remove(Caller caller, UUID context, UUID id) {
        var account = owner(caller, context);
        em.createQuery("delete from FavoriteWater f where f.account = :owner and f.area.id = :id")
                .setParameter("owner", account).setParameter("id", id).executeUpdate();
    }
}
