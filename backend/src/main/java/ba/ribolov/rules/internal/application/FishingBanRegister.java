package ba.ribolov.rules.internal.application;

import ba.ribolov.access.api.OperationalAccess;
import ba.ribolov.access.api.Role;
import ba.ribolov.access.model.RoleAssignment;
import ba.ribolov.rules.api.FishingBans;
import ba.ribolov.rules.internal.domain.FishingBan;
import ba.ribolov.waters.model.AreaJurisdiction;
import ba.ribolov.waters.model.FishingArea;
import jakarta.persistence.EntityManager;
import jakarta.persistence.EntityNotFoundException;
import jakarta.persistence.LockModeType;
import jakarta.persistence.OptimisticLockException;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * Full fishing bans of an association (POD-06). Its administrator publishes a ban for an area the association manages
 * when the ban starts, and may lift it; operators read them. A ban has its effect only while the association manages
 * the area, so in an area at any moment only the bans of the association managing it apply.
 */
@Service
@Transactional
public class FishingBanRegister implements FishingBans {
    private static final Set<Role> STAFF = Set.of(Role.ASSOCIATION_ADMIN, Role.OPERATOR);
    private static final Set<Role> ADMINISTRATOR = Set.of(Role.ASSOCIATION_ADMIN);
    /** Days of a ban start and end at midnight in this zone. */
    private static final ZoneId BUSINESS_ZONE = ZoneId.of("Europe/Sarajevo");
    private static final int LIST_LIMIT = 500;

    /**
     * WITHDRAWN: lifted before it started. ENDED: its end has passed, or the association no longer manages the area.
     * LIFTED: lifted while in effect.
     */
    public enum BanState { SCHEDULED, ACTIVE, ENDED, LIFTED, WITHDRAWN }

    public record AreaView(UUID id, String name) {}
    /**
     * {@code endsAt} is the planned end, null until further notice. {@code effectiveUntil} is when the ban stops having
     * effect: when it was lifted, its planned end, or the end of the association's jurisdiction over the area, whichever
     * comes first; {@code endsWithJurisdiction} tells that the jurisdiction decides it.
     */
    public record BanView(UUID id, Long version, AreaView area, BanState state, Instant startsAt, Instant endsAt, Instant effectiveUntil,
                          boolean endsWithJurisdiction, String reason, String createdBy, Instant createdAt, Instant liftedAt,
                          String liftedBy, String liftReason) {}
    /** A period of the association's jurisdiction over an area; {@code validUntil} is null when open-ended. */
    public record Jurisdiction(Instant validFrom, Instant validUntil) {}
    public record BanArea(UUID id, String name, List<Jurisdiction> jurisdictions) {}
    /**
     * Business dates: an empty or today's {@code firstDay} starts the ban now, a later one at its midnight. The ban lasts
     * through {@code lastDay}, or until further notice when it is empty.
     */
    public record Publish(UUID areaId, LocalDate firstDay, LocalDate lastDay, String reason) {}
    public record Lift(Long version, String reason) {}

    private final EntityManager em;
    private final OperationalAccess access;
    private final Clock clock;
    public FishingBanRegister(EntityManager em, OperationalAccess access, Clock clock) {
        this.em = em; this.access = access; this.clock = clock;
    }

    /** Bans in effect or scheduled first, then the others; each group from the latest start. */
    @Transactional(readOnly = true)
    public List<BanView> list(OperationalAccess.Caller caller, UUID contextId) {
        var context = access.require(caller, contextId, STAFF);
        var bans = em.createQuery("select b from FishingBan b join fetch b.area join fetch b.createdBy c join fetch c.user"
                        + " left join fetch b.liftedBy l left join fetch l.user where b.organization = :organization"
                        + " order by b.startsAt desc, b.id", FishingBan.class)
                .setParameter("organization", context.getOrganization()).setMaxResults(LIST_LIMIT).getResultList();
        return views(bans).stream().sorted(Comparator.comparing((BanView view) -> switch (view.state()) {
            case ACTIVE -> 0; case SCHEDULED -> 1; default -> 2; })).toList();
    }

    /** Areas the association manages now or later, with the periods of its jurisdiction, for choosing where a ban applies. */
    @Transactional(readOnly = true)
    public List<BanArea> areas(OperationalAccess.Caller caller, UUID contextId) {
        var context = access.require(caller, contextId, ADMINISTRATOR);
        var jurisdictions = em.createQuery("select j from AreaJurisdiction j join fetch j.area a where j.organization = :organization"
                        + " and (j.validUntil is null or j.validUntil > :now) order by a.name, a.id, j.validFrom", AreaJurisdiction.class)
                .setParameter("organization", context.getOrganization()).setParameter("now", now()).getResultList();
        var byArea = jurisdictions.stream().collect(Collectors.groupingBy(AreaJurisdiction::getArea, LinkedHashMap::new, Collectors.toList()));
        return byArea.entrySet().stream().map(entry -> new BanArea(entry.getKey().getId(), entry.getKey().getName(),
                entry.getValue().stream().map(j -> new Jurisdiction(j.getValidFrom(), j.getValidUntil())).toList())).toList();
    }

    /** Publishes a ban at once; it applies from its start in the area, which the association must manage at that moment. */
    public BanView publish(OperationalAccess.Caller caller, UUID contextId, Publish request) {
        var context = access.require(caller, contextId, ADMINISTRATOR);
        if (request == null) throw new IllegalArgumentException("Unesite podatke o zabrani.");
        if (request.areaId() == null) throw new IllegalArgumentException("Izaberite područje zabrane.");
        var now = now();
        var today = LocalDate.ofInstant(now, BUSINESS_ZONE);
        var firstDay = request.firstDay() == null ? today : request.firstDay();
        if (firstDay.isBefore(today)) throw new IllegalArgumentException("Zabrana ne može početi u prošlosti.");
        if (request.lastDay() != null && request.lastDay().isBefore(firstDay))
            throw new IllegalArgumentException("Posljednji dan zabrane ne može biti prije prvog.");
        Instant start = firstDay.equals(today) ? now : midnight(firstDay);
        Instant end = request.lastDay() == null ? null : midnight(request.lastDay().plusDays(1));
        // An area the association neither manages nor will manage is reported exactly like a missing one.
        var area = em.createQuery("select distinct a from AreaJurisdiction j join j.area a where j.organization = :organization"
                        + " and a.id = :id and (j.validUntil is null or j.validUntil > :now)", FishingArea.class)
                .setParameter("organization", context.getOrganization()).setParameter("id", request.areaId()).setParameter("now", now)
                .getResultStream().findFirst().orElseThrow(() -> new EntityNotFoundException("Područje nije dostupno."));
        if (jurisdictions(context, List.of(area)).stream().noneMatch(j -> j.includes(start)))
            throw new IllegalStateException("Udruženje ne upravlja područjem „" + area.getName() + "” na prvi dan zabrane. Izaberite drugi početak.");
        var ban = new FishingBan(context, area, start, end, request.reason(), now);
        em.persist(ban);
        em.flush();
        return views(List.of(ban)).get(0);
    }

    /** Lifts a ban in effect, or withdraws a scheduled one. */
    public BanView lift(OperationalAccess.Caller caller, UUID contextId, UUID id, Lift request) {
        var context = access.require(caller, contextId, ADMINISTRATOR);
        if (request == null) throw new IllegalArgumentException("Unesite razlog ukidanja.");
        if (id == null) throw new IllegalArgumentException("Zabrana je obavezna.");
        // A ban of another association is reported exactly like a missing one.
        var ban = em.createQuery("select b from FishingBan b where b.id = :id and b.organization = :organization", FishingBan.class)
                .setParameter("id", id).setParameter("organization", context.getOrganization())
                .setLockMode(LockModeType.PESSIMISTIC_WRITE).getResultStream().findFirst()
                .orElseThrow(() -> new EntityNotFoundException("Zabrana nije dostupna."));
        if (request.version() == null || !request.version().equals(ban.getVersion()))
            throw new OptimisticLockException("Podaci su promijenjeni. Osvježite pregled.");
        var state = views(List.of(ban)).get(0).state();
        if (state != BanState.SCHEDULED && state != BanState.ACTIVE)
            throw new IllegalStateException("Zabrana više ne važi, pa se ne može ukinuti.");
        ban.lift(context, request.reason(), now());
        em.flush();
        return views(List.of(ban)).get(0);
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public List<Blocking> blocking(Collection<FishingArea> areas, Instant from, Instant until) {
        if (from == null) throw new IllegalArgumentException("Početak perioda je obavezan.");
        if (areas == null || areas.isEmpty()) return List.of();
        var query = em.createQuery("select b from FishingBan b join fetch b.area where b.area in :areas"
                        + " and (b.liftedAt is null or b.liftedAt > b.startsAt)" + (until == null ? "" : " and b.startsAt < :until")
                        + " order by b.startsAt, b.id", FishingBan.class)
                .setParameter("areas", areas);
        if (until != null) query.setParameter("until", until);
        var bans = query.getResultList();
        var managed = managedUntil(bans);
        var result = new ArrayList<Blocking>();
        for (var ban : bans) {
            var effectiveUntil = earlier(ban.getEnd(), managed.get(ban.getId()));
            boolean applies = effectiveUntil == null || effectiveUntil.isAfter(ban.getStartsAt());
            if (applies && (effectiveUntil == null || effectiveUntil.isAfter(from)))
                result.add(new Blocking(ban.getId(), ban.getArea().getId(), ban.getArea().getName(), ban.getStartsAt(), effectiveUntil, ban.getReason()));
        }
        return result;
    }

    private List<BanView> views(List<FishingBan> bans) {
        if (bans.isEmpty()) return List.of();
        var managed = managedUntil(bans);
        var now = clock.instant();
        return bans.stream().map(ban -> {
            Instant jurisdictionEnd = managed.get(ban.getId());
            Instant end = ban.getEnd();
            Instant effectiveUntil = earlier(end, jurisdictionEnd);
            boolean byJurisdiction = jurisdictionEnd != null && (end == null || jurisdictionEnd.isBefore(end));
            return new BanView(ban.getId(), ban.getVersion(), new AreaView(ban.getArea().getId(), ban.getArea().getName()),
                    state(ban, effectiveUntil, now), ban.getStartsAt(), ban.getEndsAt(), effectiveUntil, byJurisdiction, ban.getReason(),
                    ban.getCreatedBy().getUser().getDisplayName(), ban.getCreatedAt(), ban.getLiftedAt(),
                    ban.getLiftedBy() == null ? null : ban.getLiftedBy().getUser().getDisplayName(), ban.getLiftReason());
        }).toList();
    }
    private static BanState state(FishingBan ban, Instant effectiveUntil, Instant now) {
        if (ban.isWithdrawn()) return BanState.WITHDRAWN;
        // The association no longer manages the area when the ban would start, so it never applies.
        if (effectiveUntil != null && !effectiveUntil.isAfter(ban.getStartsAt())) return BanState.ENDED;
        if (now.isBefore(ban.getStartsAt())) return BanState.SCHEDULED;
        if (effectiveUntil == null || now.isBefore(effectiveUntil)) return BanState.ACTIVE;
        return ban.getLiftedAt() != null ? BanState.LIFTED : BanState.ENDED;
    }

    /**
     * For each ban, when the issuer stops managing its area without interruption from the ban's start; null while the
     * jurisdiction is open-ended, the start itself when the issuer does not manage the area then.
     */
    private Map<UUID, Instant> managedUntil(List<FishingBan> bans) {
        var jurisdictions = em.createQuery("select j from AreaJurisdiction j where j.area in :areas order by j.validFrom, j.id", AreaJurisdiction.class)
                .setParameter("areas", bans.stream().map(FishingBan::getArea).distinct().toList()).getResultList();
        var result = new java.util.HashMap<UUID, Instant>();
        for (var ban : bans) {
            Instant covered = ban.getStartsAt();
            for (var jurisdiction : jurisdictions) {
                if (!jurisdiction.getArea().getId().equals(ban.getArea().getId())
                        || !jurisdiction.getOrganization().getId().equals(ban.getOrganization().getId())) continue;
                if (jurisdiction.getValidFrom().isAfter(covered)) break;
                if (jurisdiction.getValidUntil() == null) { covered = null; break; }
                if (jurisdiction.getValidUntil().isAfter(covered)) covered = jurisdiction.getValidUntil();
            }
            result.put(ban.getId(), covered);
        }
        return result;
    }
    private List<AreaJurisdiction> jurisdictions(RoleAssignment context, List<FishingArea> areas) {
        return em.createQuery("select j from AreaJurisdiction j where j.organization = :organization and j.area in :areas order by j.validFrom",
                AreaJurisdiction.class).setParameter("organization", context.getOrganization()).setParameter("areas", areas).getResultList();
    }
    /** The earlier of two moments, where null means never. */
    private static Instant earlier(Instant a, Instant b) {
        if (a == null) return b;
        if (b == null) return a;
        return a.isBefore(b) ? a : b;
    }
    private static Instant midnight(LocalDate day) { return day.atStartOfDay(BUSINESS_ZONE).toInstant(); }
    private Instant now() { return clock.instant().truncatedTo(ChronoUnit.MICROS); }
}
