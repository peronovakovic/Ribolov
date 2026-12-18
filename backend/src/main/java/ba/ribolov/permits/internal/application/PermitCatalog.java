package ba.ribolov.permits.internal.application;

import ba.ribolov.access.api.OperationalAccess;
import ba.ribolov.access.api.Role;
import ba.ribolov.access.model.RoleAssignment;
import ba.ribolov.permits.internal.domain.PermitProduct;
import ba.ribolov.permits.internal.domain.ProductVersion;
import ba.ribolov.permits.internal.domain.ProductVersion.Duration;
import ba.ribolov.permits.internal.domain.ProductVersion.Offer;
import ba.ribolov.permits.internal.domain.ProductVersion.Purpose;
import ba.ribolov.waters.model.AreaJurisdiction;
import ba.ribolov.waters.model.FishingArea;
import jakarta.persistence.EntityManager;
import jakarta.persistence.EntityNotFoundException;
import jakarta.persistence.LockModeType;
import jakarta.persistence.OptimisticLockException;
import java.math.RoundingMode;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * The permit catalog of an association. Its administrator prepares a version of a product as a draft and
 * publishes it; a published version never changes, and a change of price or terms is a new version. Operators
 * read the published versions. Every area of a version must be managed by the association for the whole offer.
 */
@Service
@Transactional
public class PermitCatalog {
    private static final Set<Role> STAFF = Set.of(Role.ASSOCIATION_ADMIN, Role.OPERATOR);
    private static final Set<Role> ADMINISTRATOR = Set.of(Role.ASSOCIATION_ADMIN);
    /** The offer runs by business dates, from midnight to midnight in this zone. */
    private static final ZoneId BUSINESS_ZONE = ZoneId.of("Europe/Sarajevo");
    private static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("dd.MM.yyyy.");

    /** DRAFT is seen by the administrator only. A published version is UPCOMING, CURRENT or PAST on the business date. */
    public enum VersionState { DRAFT, UPCOMING, CURRENT, PAST }
    /** OFFERED: a version is current today. NOT_OFFERED: published versions exist, but none is current or upcoming. */
    public enum ProductState { DRAFT, UPCOMING, OFFERED, NOT_OFFERED, RETIRED }

    public record AreaView(UUID id, String name) {}
    /**
     * Dates are business dates; {@code validUntil} and {@code effectiveUntil} are the first days that are no longer
     * offered. {@code effectiveUntil} also takes the next published version into account; null means open-ended.
     */
    public record VersionView(UUID id, Long version, VersionState state, String name, Purpose purpose, boolean membershipRequired,
                              String price, String exemptionBasis, Duration duration, Integer maxDays, LocalDate validFrom,
                              LocalDate validUntil, LocalDate effectiveUntil, String terms, List<AreaView> areas,
                              String createdBy, Instant createdAt, String publishedBy, Instant publishedAt) {}
    /** Published versions by their first day, then the draft if there is one and the caller may see it. */
    public record ProductView(UUID id, Long version, String name, ProductState state, Instant createdAt, String createdBy,
                              Instant retiredAt, String retiredBy, List<VersionView> versions) {}
    /** A period of the association's jurisdiction over an area; {@code validUntil} is null when open-ended. */
    public record Jurisdiction(Instant validFrom, Instant validUntil) {}
    public record CoverageArea(UUID id, String name, List<Jurisdiction> jurisdictions) {}
    /** {@code version} is the version of the draft; it is ignored when a product is created. */
    public record Draft(Long version, String name, Purpose purpose, Boolean membershipRequired, String price, String exemptionBasis,
                        Duration duration, Integer maxDays, LocalDate validFrom, LocalDate validUntil, String terms, List<UUID> areaIds) {
        Offer offer() {
            return new Offer(name, purpose, membershipRequired, price, exemptionBasis, duration, maxDays, validFrom, validUntil, terms);
        }
    }
    /** {@code version} is the version of the draft to publish, or of the product to retire. */
    public record Confirm(Long version) {}

    private final EntityManager em;
    private final OperationalAccess access;
    private final Clock clock;
    public PermitCatalog(EntityManager em, OperationalAccess access, Clock clock) {
        this.em = em; this.access = access; this.clock = clock;
    }

    @Transactional(readOnly = true)
    public List<ProductView> list(OperationalAccess.Caller caller, UUID contextId) {
        var context = access.require(caller, contextId, STAFF);
        return views(context, em.createQuery("select p from PermitProduct p where p.organization = :organization order by p.createdAt, p.id",
                PermitProduct.class).setParameter("organization", context.getOrganization()).setMaxResults(200).getResultList());
    }

    @Transactional(readOnly = true)
    public ProductView get(OperationalAccess.Caller caller, UUID contextId, UUID id) {
        var context = access.require(caller, contextId, STAFF);
        return views(context, List.of(requireOwn(context, id, false))).stream().findFirst()
                .orElseThrow(() -> new EntityNotFoundException("Proizvod nije dostupan."));
    }

    /** Areas the association manages now or later, with the periods of its jurisdiction, for choosing a coverage. */
    @Transactional(readOnly = true)
    public List<CoverageArea> areas(OperationalAccess.Caller caller, UUID contextId) {
        var context = access.require(caller, contextId, ADMINISTRATOR);
        var jurisdictions = em.createQuery("select j from AreaJurisdiction j join fetch j.area a where j.organization = :organization"
                        + " and (j.validUntil is null or j.validUntil > :now) order by a.name, a.id, j.validFrom", AreaJurisdiction.class)
                .setParameter("organization", context.getOrganization()).setParameter("now", clock.instant()).getResultList();
        var byArea = jurisdictions.stream().collect(Collectors.groupingBy(j -> j.getArea(), java.util.LinkedHashMap::new, Collectors.toList()));
        return byArea.entrySet().stream().map(entry -> new CoverageArea(entry.getKey().getId(), entry.getKey().getName(),
                entry.getValue().stream().map(j -> new Jurisdiction(j.getValidFrom(), j.getValidUntil())).toList())).toList();
    }

    /** A new product starts as a draft that only the administrator sees. */
    public ProductView create(OperationalAccess.Caller caller, UUID contextId, Draft request) {
        var context = access.require(caller, contextId, ADMINISTRATOR);
        if (request == null) throw new IllegalArgumentException("Unesite podatke o proizvodu.");
        var product = new PermitProduct(context, now());
        var draft = new ProductVersion(product, context, request.offer(), areas(context, request.areaIds(), request.validFrom(), request.validUntil()), now(), today());
        em.persist(product);
        em.persist(draft);
        em.flush();
        return views(context, List.of(product)).get(0);
    }

    public ProductView saveDraft(OperationalAccess.Caller caller, UUID contextId, UUID id, Draft request) {
        var context = access.require(caller, contextId, ADMINISTRATOR);
        if (request == null) throw new IllegalArgumentException("Unesite podatke o proizvodu.");
        // Locked like publishing and retiring, so that the product and then its draft are always locked in that order.
        var product = requireOwn(context, id, true);
        var draft = draft(product);
        version(request.version(), draft.getVersion());
        draft.revise(context, request.offer(), areas(context, request.areaIds(), request.validFrom(), request.validUntil()), today());
        em.flush();
        return views(context, List.of(product)).get(0);
    }

    /** Starts a new version from the latest published one; the product has at most one draft at a time. */
    public ProductView newDraft(OperationalAccess.Caller caller, UUID contextId, UUID id) {
        var context = access.require(caller, contextId, ADMINISTRATOR);
        var product = requireOwn(context, id, true);
        if (product.isRetired()) throw new IllegalStateException("Proizvod je povučen iz prodaje i ne dobija nove verzije.");
        var versions = versions(List.of(product));
        if (versions.stream().anyMatch(version -> !version.isPublished()))
            throw new IllegalStateException("Proizvod već ima nacrt nove verzije. Osvježite pregled.");
        var latest = versions.stream().filter(ProductVersion::isPublished).max(Comparator.comparing(ProductVersion::getValidFrom))
                .orElseThrow(() -> new IllegalStateException("Proizvod još nema objavljenu verziju."));
        em.persist(ProductVersion.draftFrom(latest, context, now(), today()));
        em.flush();
        return views(context, List.of(product)).get(0);
    }

    /**
     * Publishes the draft. The product is locked first, so that publishing and retiring it are decided one after the
     * other. Every area must be managed by the association from the first day of the offer to its end, or for good
     * when the offer has no end.
     */
    public ProductView publish(OperationalAccess.Caller caller, UUID contextId, UUID id, Confirm request) {
        var context = access.require(caller, contextId, ADMINISTRATOR);
        if (request == null) throw new IllegalArgumentException("Potvrdite objavu.");
        var product = requireOwn(context, id, true);
        var draft = draft(product);
        version(request.version(), draft.getVersion());
        // Everything is checked before the draft changes.
        draft.requirePublishable(context, today());
        if (versions(List.of(product)).stream().anyMatch(version -> version.isPublished() && version.getValidFrom().equals(draft.getValidFrom())))
            throw new IllegalStateException("Verzija s tim prvim danom ponude je već objavljena. Izaberite drugi početak.");
        coverage(context, draft);
        draft.publish(context, now(), today());
        em.flush();
        return views(context, List.of(product)).get(0);
    }

    /** Takes the product out of new sales for good; published versions and the draft stay in its history. */
    public ProductView retire(OperationalAccess.Caller caller, UUID contextId, UUID id, Confirm request) {
        var context = access.require(caller, contextId, ADMINISTRATOR);
        if (request == null) throw new IllegalArgumentException("Potvrdite povlačenje.");
        var product = requireOwn(context, id, true);
        version(request.version(), product.getVersion());
        product.retire(context, now());
        em.flush();
        return views(context, List.of(product)).get(0);
    }

    /** DOZ-01: the offer of every area lies within the issuer's jurisdiction, which may be several consecutive periods. */
    private void coverage(RoleAssignment context, ProductVersion draft) {
        var jurisdictions = jurisdictions(context, draft.getAreas());
        for (var area : draft.getAreas().stream().sorted(Comparator.comparing(FishingArea::getName)).toList()) {
            Instant covered = coveredUntil(area, jurisdictions, draft.getValidFrom(), draft.getValidUntil());
            if (covered == null) continue;
            if (covered.equals(start(draft.getValidFrom()))) throw new IllegalStateException(
                    "Udruženje nema nadležnost nad područjem „" + area.getName() + "” na prvi dan ponude. Uklonite područje ili promijenite početak.");
            // The offer may end on the first day that starts after the jurisdiction ended, so its last day is the one before.
            LocalDate lastDay = LocalDate.ofInstant(covered, BUSINESS_ZONE).minusDays(1);
            throw new IllegalStateException("Nadležnost udruženja nad područjem „" + area.getName() + "” prestaje prije kraja ponude. "
                    + (lastDay.isBefore(draft.getValidFrom()) ? "Uklonite područje." : "Posljednji dan ponude može biti najkasnije "
                    + lastDay.format(DAY) + ", ili uklonite područje."));
        }
    }

    private List<AreaJurisdiction> jurisdictions(RoleAssignment context, Set<FishingArea> areas) {
        return em.createQuery("select j from AreaJurisdiction j join fetch j.area where j.organization = :organization and j.area in :areas"
                        + " order by j.validFrom", AreaJurisdiction.class)
                .setParameter("organization", context.getOrganization()).setParameter("areas", areas).getResultList();
    }

    private static Instant start(LocalDate day) { return day.atStartOfDay(BUSINESS_ZONE).toInstant(); }

    /** Null when the jurisdiction covers the whole offer; otherwise the moment its consecutive periods stop covering it. */
    private static Instant coveredUntil(FishingArea area, List<AreaJurisdiction> jurisdictions, LocalDate first, LocalDate until) {
        Instant end = until == null ? null : start(until);
        Instant covered = start(first);
        for (var jurisdiction : jurisdictions) {
            if (!jurisdiction.getArea().getId().equals(area.getId()) || jurisdiction.getValidFrom().isAfter(covered)) continue;
            if (jurisdiction.getValidUntil() == null) return null;
            if (jurisdiction.getValidUntil().isAfter(covered)) covered = jurisdiction.getValidUntil();
        }
        return end != null && !covered.isBefore(end) ? null : covered;
    }

    /**
     * Areas are chosen among those the association manages now or later; any other area is reported as unavailable. With
     * none chosen, the coverage is every area the association manages for the whole offer, as an association with a
     * single area does not pick it.
     */
    private Set<FishingArea> areas(RoleAssignment context, List<UUID> ids, LocalDate first, LocalDate until) {
        if (ids == null || ids.isEmpty()) return allAreas(context, first, until);
        var wanted = new LinkedHashSet<>(ids);
        if (wanted.contains(null)) throw new IllegalArgumentException("Područje je obavezno.");
        if (wanted.size() > ProductVersion.MAX_AREAS)
            throw new IllegalArgumentException("Proizvod može obuhvatiti najviše " + ProductVersion.MAX_AREAS + " područja.");
        var found = em.createQuery("select distinct a from AreaJurisdiction j join j.area a where j.organization = :organization"
                        + " and a.id in :ids and (j.validUntil is null or j.validUntil > :now)", FishingArea.class)
                .setParameter("organization", context.getOrganization()).setParameter("ids", wanted).setParameter("now", clock.instant())
                .getResultList();
        if (found.size() != wanted.size()) throw new EntityNotFoundException("Područje nije dostupno.");
        return new HashSet<>(found);
    }

    private Set<FishingArea> allAreas(RoleAssignment context, LocalDate first, LocalDate until) {
        // The offer itself is checked when the version is built; without a valid offer there is nothing to cover yet.
        if (first == null || (until != null && !until.isAfter(first))) return Set.of();
        var managed = new HashSet<>(em.createQuery("select distinct a from AreaJurisdiction j join j.area a where j.organization = :organization"
                        + " and (j.validUntil is null or j.validUntil > :now)", FishingArea.class)
                .setParameter("organization", context.getOrganization()).setParameter("now", clock.instant()).getResultList());
        if (managed.isEmpty()) throw new IllegalArgumentException("Udruženje nema područja u nadležnosti. Nadležnost dodjeljuje sistemski administrator.");
        var jurisdictions = jurisdictions(context, managed);
        managed.removeIf(area -> coveredUntil(area, jurisdictions, first, until) != null);
        if (managed.isEmpty()) throw new IllegalArgumentException(
                "Udruženje nema nijedno područje u nadležnosti za cijelu ponudu. Izaberite područja ili promijenite trajanje ponude.");
        if (managed.size() > ProductVersion.MAX_AREAS)
            throw new IllegalArgumentException("Udruženje ima više od " + ProductVersion.MAX_AREAS + " područja; izaberite ona koja dozvola obuhvata.");
        return managed;
    }

    /** A product of another association is reported exactly like a missing one. */
    private PermitProduct requireOwn(RoleAssignment context, UUID id, boolean lock) {
        if (id == null) throw new IllegalArgumentException("Proizvod je obavezan.");
        var query = em.createQuery("select p from PermitProduct p where p.id = :id and p.organization = :organization", PermitProduct.class)
                .setParameter("id", id).setParameter("organization", context.getOrganization());
        if (lock) query.setLockMode(LockModeType.PESSIMISTIC_WRITE);
        return query.getResultStream().findFirst().orElseThrow(() -> new EntityNotFoundException("Proizvod nije dostupan."));
    }
    private ProductVersion draft(PermitProduct product) {
        return versions(List.of(product)).stream().filter(version -> !version.isPublished()).findFirst()
                .orElseThrow(() -> new IllegalStateException("Proizvod nema nacrt. Osvježite pregled."));
    }
    private List<ProductVersion> versions(List<PermitProduct> products) {
        return em.createQuery("select v from ProductVersion v where v.product in :products order by v.validFrom, v.id", ProductVersion.class)
                .setParameter("products", products).getResultList();
    }

    private List<ProductView> views(RoleAssignment context, List<PermitProduct> products) {
        if (products.isEmpty()) return List.of();
        boolean administrator = context.getRole() == Role.ASSOCIATION_ADMIN;
        // Operators see published versions only; the database applies the same rule.
        var all = em.createQuery("select distinct v from ProductVersion v join fetch v.createdBy c join fetch c.user"
                        + " left join fetch v.publishedBy b left join fetch b.user left join fetch v.areas"
                        + " where v.product in :products" + (administrator ? "" : " and v.publishedAt is not null"), ProductVersion.class)
                .setParameter("products", products).getResultList();
        Map<UUID, List<ProductVersion>> byProduct = all.stream().collect(Collectors.groupingBy(v -> v.getProduct().getId()));
        var today = today();
        var result = new ArrayList<ProductView>();
        for (var product : products) {
            var own = byProduct.getOrDefault(product.getId(), List.of());
            // A product that was never published does not exist for operators.
            if (own.isEmpty() && !administrator) continue;
            var published = own.stream().filter(ProductVersion::isPublished).sorted(Comparator.comparing(ProductVersion::getValidFrom)).toList();
            var views = new ArrayList<VersionView>();
            for (int i = 0; i < published.size(); i++) {
                var version = published.get(i);
                LocalDate next = i + 1 < published.size() ? published.get(i + 1).getValidFrom() : null;
                LocalDate until = version.getValidUntil() == null ? next : next == null || version.getValidUntil().isBefore(next) ? version.getValidUntil() : next;
                var state = version.getValidFrom().isAfter(today) ? VersionState.UPCOMING
                        : until == null || today.isBefore(until) ? VersionState.CURRENT : VersionState.PAST;
                views.add(view(version, state, until));
            }
            own.stream().filter(version -> !version.isPublished()).forEach(draft -> views.add(view(draft, VersionState.DRAFT, draft.getValidUntil())));
            ProductState state = product.isRetired() ? ProductState.RETIRED
                    : views.stream().anyMatch(v -> v.state() == VersionState.CURRENT) ? ProductState.OFFERED
                    : views.stream().anyMatch(v -> v.state() == VersionState.UPCOMING) ? ProductState.UPCOMING
                    : published.isEmpty() ? ProductState.DRAFT : ProductState.NOT_OFFERED;
            // The name in force today, otherwise the next one, the last one or the draft's.
            String name = views.stream().filter(v -> v.state() == VersionState.CURRENT).findFirst()
                    .or(() -> views.stream().filter(v -> v.state() == VersionState.UPCOMING).findFirst())
                    .or(() -> published.isEmpty() ? views.stream().findFirst() : views.stream().filter(v -> v.state() == VersionState.PAST).reduce((a, b) -> b))
                    .map(VersionView::name).orElse("");
            result.add(new ProductView(product.getId(), product.getVersion(), name, state, product.getCreatedAt(),
                    product.getCreatedBy().getUser().getDisplayName(), product.getRetiredAt(),
                    product.getRetiredBy() == null ? null : product.getRetiredBy().getUser().getDisplayName(), views));
        }
        return result;
    }
    private static VersionView view(ProductVersion version, VersionState state, LocalDate effectiveUntil) {
        return new VersionView(version.getId(), version.getVersion(), state, version.getName(), version.getPurpose(), version.isMembershipRequired(),
                version.getPrice().setScale(2, RoundingMode.UNNECESSARY).toPlainString(), version.getExemptionBasis(), version.getDuration(),
                version.getMaxDays(), version.getValidFrom(), version.getValidUntil(), effectiveUntil, version.getTerms(),
                version.getAreas().stream().sorted(Comparator.comparing(FishingArea::getName).thenComparing(FishingArea::getId))
                        .map(area -> new AreaView(area.getId(), area.getName())).toList(),
                version.getCreatedBy().getUser().getDisplayName(), version.getCreatedAt(),
                version.getPublishedBy() == null ? null : version.getPublishedBy().getUser().getDisplayName(), version.getPublishedAt());
    }
    private void version(Long expected, Long actual) {
        if (expected == null || !expected.equals(actual)) throw new OptimisticLockException("Podaci su promijenjeni. Osvježite pregled.");
    }
    private LocalDate today() { return LocalDate.ofInstant(clock.instant(), BUSINESS_ZONE); }
    private Instant now() { return clock.instant().truncatedTo(ChronoUnit.MICROS); }
}
