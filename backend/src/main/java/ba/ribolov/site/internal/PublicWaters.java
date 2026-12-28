package ba.ribolov.site.internal;

import ba.ribolov.permits.api.PermitOffers;
import ba.ribolov.rules.api.FishingBans;
import ba.ribolov.waters.model.AreaGuide;
import jakarta.persistence.EntityManager;
import jakarta.persistence.EntityNotFoundException;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Anonymous read model. No principal, personal records, internal decisions or staff remarks. */
@Service
@Transactional(readOnly = true)
public class PublicWaters {
    public record Water(UUID id, String title, AreaGuide.Kind kind, String area, String association,
                        Double latitude, Double longitude) {}
    public record Page(List<Water> items, int page, boolean hasNext) {}
    public record Details(Water water, String directions, String rules, UUID associationId, String contactEmail,
                          String contactPhone, Instant checkedAt, List<AssociationSite.Ban> bans, List<PermitOffers.Offer> permits) {}

    private static final int SIZE = 24;
    private static final String PUBLISHED = """
            from AreaGuide g join fetch g.jurisdiction j join fetch j.area a join fetch j.organization o
            where g.published = true and o.status = ACTIVE and o.type = ASSOCIATION
              and j.validFrom <= :now and (j.validUntil is null or j.validUntil > :now)
            """;
    private final EntityManager em;
    private final PermitOffers offers;
    private final FishingBans bans;
    private final Clock clock;
    private final boolean databaseContext;

    PublicWaters(EntityManager em, PermitOffers offers, FishingBans bans, Clock clock,
                 @Value("${ribolov.database.identity-context:true}") boolean databaseContext) {
        this.em = em; this.offers = offers; this.bans = bans; this.clock = clock; this.databaseContext = databaseContext;
    }

    private Instant start() {
        if (databaseContext) em.createNativeQuery("select set_config('ribolov.public_waters', 'on', true)").getSingleResult();
        return clock.instant();
    }

    private Water water(AreaGuide guide) {
        var period = guide.getJurisdiction();
        return new Water(period.getArea().getId(), guide.getTitle(), guide.getKind(), period.getArea().getName(),
                period.getOrganization().getName(), guide.getLatitude(), guide.getLongitude());
    }

    public Page search(String search, AreaGuide.Kind kind, int page) {
        String term = search == null ? "" : search.strip();
        if (term.length() > 120 || page < 0 || page > 10000) throw new IllegalArgumentException("Provjerite pojam i stranicu pretrage.");
        var now = start();
        String filter = term.isEmpty() ? "" : " and (" + AssociationSite.foldedNameExpression("g.title") + " like :term escape '!' or "
                + AssociationSite.foldedNameExpression("a.name") + " like :term escape '!' or "
                + AssociationSite.foldedNameExpression("o.name") + " like :term escape '!')";
        var query = em.createQuery("select g " + PUBLISHED + filter + (kind == null ? "" : " and g.kind = :kind")
                        + " order by lower(g.title), a.id", AreaGuide.class)
                .setParameter("now", now).setFirstResult(page * SIZE).setMaxResults(SIZE + 1);
        if (kind != null) query.setParameter("kind", kind);
        if (!term.isEmpty()) query.setParameter("term", "%" + AssociationSite.fold(term)
                .replace("!", "!!").replace("%", "!%").replace("_", "!_") + "%");
        var rows = query.getResultList();
        return new Page(rows.stream().limit(SIZE).map(this::water).toList(), page, rows.size() > SIZE);
    }

    public Water location(UUID areaId) {
        var guide = em.createQuery("select g " + PUBLISHED + " and a.id = :area", AreaGuide.class)
                .setParameter("now", start()).setParameter("area", areaId).getResultStream().findFirst()
                .orElseThrow(EntityNotFoundException::new);
        return water(guide);
    }

    public Details details(UUID areaId) {
        var now = start();
        var guide = em.createQuery("select g " + PUBLISHED + " and a.id = :area", AreaGuide.class)
                .setParameter("now", now).setParameter("area", areaId).getResultStream().findFirst()
                .orElseThrow(EntityNotFoundException::new);
        var period = guide.getJurisdiction();
        var issuer = period.getOrganization();
        var day = LocalDate.ofInstant(now, AssociationSite.BUSINESS_ZONE);
        var coverage = em.createQuery("""
                select j.area.id from AreaGuide g join g.jurisdiction j
                where g.published = true and j.organization = :issuer and j.validFrom <= :now
                  and (j.validUntil is null or j.validUntil > :now)
                """, UUID.class).setParameter("issuer", issuer).setParameter("now", now).getResultList();
        var prices = offers.offered(issuer, day).stream()
                .filter(p -> p.areas().stream().anyMatch(a -> areaId.equals(a.id())))
                .filter(p -> p.areas().stream().allMatch(a -> coverage.contains(a.id())))
                .filter(p -> period.getValidUntil() == null
                        || p.validFrom().atStartOfDay(AssociationSite.BUSINESS_ZONE).toInstant().isBefore(period.getValidUntil()))
                .toList();
        var restrictions = bans.blocking(List.of(period.getArea()), now, period.getValidUntil()).stream()
                .map(b -> new AssociationSite.Ban(b.from(), b.until(), b.reason())).toList();
        return new Details(water(guide), guide.getDirections(), guide.getRules(), issuer.getId(),
                issuer.getContactEmail(), issuer.getContactPhone(), now, restrictions, prices);
    }
}
