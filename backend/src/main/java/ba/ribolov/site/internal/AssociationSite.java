package ba.ribolov.site.internal;

import ba.ribolov.access.api.PortalAccounts;
import ba.ribolov.membership.model.MembershipCategory;
import ba.ribolov.membership.model.MembershipFee;
import ba.ribolov.organizations.api.OrganizationManagement;
import ba.ribolov.organizations.model.Organization;
import ba.ribolov.organizations.model.OrganizationStatus;
import ba.ribolov.organizations.model.OrganizationType;
import ba.ribolov.permits.api.PermitOffers;
import ba.ribolov.rules.api.FishingBans;
import ba.ribolov.waters.model.AreaJurisdiction;
import ba.ribolov.waters.model.FishingArea;
import jakarta.persistence.EntityManager;
import jakarta.persistence.EntityNotFoundException;
import java.math.RoundingMode;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.Collectors;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Reads the public web site of active associations for any signed-in user. Every call binds its transaction to the
 * caller's identity in the site mode, so row policies show only what is public, and the site writes nothing.
 */
@Service
@Transactional(readOnly = true)
public class AssociationSite {
    static final ZoneId BUSINESS_ZONE = ZoneId.of("Europe/Sarajevo");
    /** More associations than any search of the site needs to show at once. */
    static final int LIMIT = 200;

    public record Association(UUID id, String name, Instant emblemUpdatedAt) {}
    /** {@code until} is null while a ban lasts until further notice. */
    public record Ban(Instant from, Instant until, String reason) {}
    /** An area the association manages now, or from {@code managedFrom} when it takes it over later. */
    public record Area(UUID id, String name, Instant managedFrom, List<Ban> bans) {}
    /** The price in force today, or the next one when the category has none yet; in BAM with two decimals. */
    public record MembershipPrice(UUID categoryId, String name, String amount, LocalDate validFrom) {}
    public record Site(UUID id, String name, String contactEmail, String contactPhone, Instant emblemUpdatedAt, LocalDate day,
                       List<Area> areas, List<PermitOffers.Offer> permits, List<MembershipPrice> membership) {}

    private final EntityManager em;
    private final PortalAccounts accounts;
    private final OrganizationManagement organizations;
    private final PermitOffers offers;
    private final FishingBans bans;
    private final Clock clock;
    public AssociationSite(EntityManager em, PortalAccounts accounts, OrganizationManagement organizations, PermitOffers offers,
                           FishingBans bans, Clock clock) {
        this.em = em; this.accounts = accounts; this.organizations = organizations; this.offers = offers; this.bans = bans; this.clock = clock;
    }

    // PostgreSQL's C locale lowercases ASCII only. Fold both cases of the local letters explicitly.
    private static final String FOLDED_NAME = foldedNameExpression("o.name");

    static String foldedNameExpression(String column) {
        String expression = "lower(" + column + ")";
        for (String letter : List.of("Š", "Č", "Ć", "Ž", "Đ", "š", "č", "ć", "ž", "đ"))
            expression = "replace(" + expression + ", '" + letter + "', '" + fold(letter) + "')";
        return expression;
    }

    /** Lower case without diacritics; đ is dj ("trebisnjica" finds "Trebišnjica"). */
    static String fold(String value) {
        return java.text.Normalizer.normalize(value.toLowerCase(java.util.Locale.ROOT).replace("đ", "dj"), java.text.Normalizer.Form.NFD)
                .replaceAll("\\p{M}", "");
    }

    /** Active associations whose name contains the search, without case or diacritics, by name. */
    public List<Association> associations(PortalAccounts.Caller caller, String search) {
        accounts.requireSiteReader(caller);
        var term = search == null ? "" : search.strip();
        if (term.length() > 120) throw new IllegalArgumentException("Pretraga je preduga.");
        var found = em.createQuery("select o from Organization o where o.type = :type and o.status = :status"
                        + " and " + FOLDED_NAME + " like :term order by lower(o.name), o.id", Organization.class)
                .setParameter("type", OrganizationType.ASSOCIATION).setParameter("status", OrganizationStatus.ACTIVE)
                .setParameter("term", "%" + fold(term).replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_") + "%")
                .setMaxResults(LIMIT).getResultList();
        var emblems = organizations.emblemUpdates(found.stream().map(Organization::getId).toList());
        return found.stream().map(o -> new Association(o.getId(), o.getName(), emblems.get(o.getId()))).toList();
    }

    public Site site(PortalAccounts.Caller caller, UUID id) {
        accounts.requireSiteReader(caller);
        var association = require(id);
        var now = clock.instant().truncatedTo(ChronoUnit.MICROS);
        var today = LocalDate.ofInstant(now, BUSINESS_ZONE);
        var emblem = organizations.emblemUpdates(List.of(id)).get(id);
        return new Site(id, association.getName(), association.getContactEmail(), association.getContactPhone(), emblem, today,
                areas(association, now), offers.offered(association, today), membership(association, today));
    }

    public Optional<OrganizationManagement.Emblem> emblem(PortalAccounts.Caller caller, UUID id) {
        accounts.requireSiteReader(caller);
        require(id);
        return organizations.emblem(id);
    }

    private Organization require(UUID id) {
        var association = id == null ? null : em.find(Organization.class, id);
        if (association == null || association.getType() != OrganizationType.ASSOCIATION || association.getStatus() != OrganizationStatus.ACTIVE)
            throw new EntityNotFoundException("Udruženje nije dostupno.");
        return association;
    }

    /** The areas managed now or later, with the bans in them from now on; the earliest period of each area counts. */
    private List<Area> areas(Organization association, Instant now) {
        var periods = em.createQuery("select j from AreaJurisdiction j join fetch j.area where j.organization = :association"
                        + " and (j.validUntil is null or j.validUntil > :now) order by j.validFrom, j.id", AreaJurisdiction.class)
                .setParameter("association", association).setParameter("now", now).getResultList();
        var managed = new LinkedHashMap<FishingArea, Instant>();
        for (var period : periods) managed.putIfAbsent(period.getArea(), period.getValidFrom());
        var blocking = bans.blocking(managed.keySet(), now, null).stream()
                .collect(Collectors.groupingBy(FishingBans.Blocking::areaId));
        return managed.entrySet().stream()
                .map(entry -> new Area(entry.getKey().getId(), entry.getKey().getName(), entry.getValue().isAfter(now) ? entry.getValue() : null,
                        blocking.getOrDefault(entry.getKey().getId(), List.of()).stream()
                                .map(ban -> new Ban(ban.from(), ban.until(), ban.reason())).toList()))
                .sorted(Comparator.comparing(Area::name, String.CASE_INSENSITIVE_ORDER)).toList();
    }

    private List<MembershipPrice> membership(Organization association, LocalDate today) {
        var categories = em.createQuery("select distinct c from MembershipCategory c left join fetch c.fees"
                        + " where c.organization = :association and c.retiredAt is null", MembershipCategory.class)
                .setParameter("association", association).getResultList();
        return categories.stream().map(category -> category.feeOn(today).or(() -> category.getFees().stream()
                                .filter(fee -> fee.getValidFrom().isAfter(today)).min(Comparator.comparing(MembershipFee::getValidFrom)))
                        .map(fee -> new MembershipPrice(category.getId(), category.getName(),
                                fee.getAmount().setScale(2, RoundingMode.UNNECESSARY).toPlainString(), fee.getValidFrom())))
                .flatMap(Optional::stream)
                .sorted(Comparator.comparing(MembershipPrice::name, String.CASE_INSENSITIVE_ORDER)).toList();
    }
}
