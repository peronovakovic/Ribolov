package ba.ribolov.access.internal.territory;

import ba.ribolov.access.api.Role;
import ba.ribolov.access.internal.administration.AdminAuthorization;
import ba.ribolov.access.internal.administration.AdminCaller;
import ba.ribolov.access.internal.administration.AdminViews;
import ba.ribolov.access.internal.domain.AdministrationEvent;
import ba.ribolov.access.model.RoleAssignment;
import ba.ribolov.access.model.TerritorialAuthorization;
import ba.ribolov.organizations.api.OrganizationManagement;
import ba.ribolov.organizations.model.Organization;
import ba.ribolov.waters.api.AreaManagement;
import ba.ribolov.waters.model.AreaJurisdiction;
import ba.ribolov.waters.model.FishingArea;
import jakarta.persistence.*;
import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.*;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import static ba.ribolov.access.internal.domain.AdministrationEvent.Action.*;

/**
 * The system administrator records areas and which association manages them; the administrator of
 * that association decides in which of its areas each of its wardens may work.
 */
@Service
@Transactional
public class TerritoryService {
    public record AreaSummary(UUID id, String name) {}
    public record Authorization(UUID id, Long version, UUID assignmentId, AdminViews.UserSummary warden,
                                AreaManagement.OrganizationView organization, AreaSummary area,
                                Instant validFrom, Instant validUntil, Instant revokedAt, String status) {}
    public record Grant(UUID assignmentId, UUID areaId, Instant validFrom, Instant validUntil, String reason) {}
    /** A warden whose authorization for the area has neither been revoked nor ended; an area may have several. */
    public record AreaWarden(UUID authorizationId, Long version, AdminViews.UserSummary warden,
                             AreaManagement.OrganizationView organization, Instant validFrom, Instant validUntil, String status) {}
    public record AreaRow(UUID id, Long version, String name, AreaManagement.JurisdictionView jurisdiction, List<AreaWarden> wardens) {}
    public record AreaPage(List<AreaRow> items, int page, boolean hasNext) {}

    private final EntityManager em;
    private final AdminAuthorization authorization;
    private final AreaManagement areas;
    private final Clock clock;
    public TerritoryService(EntityManager em, AdminAuthorization authorization, AreaManagement areas, Clock clock) {
        this.em = em; this.authorization = authorization; this.areas = areas; this.clock = clock;
    }

    @Transactional(readOnly = true)
    public AreaManagement.Page areas(AdminCaller caller, UUID contextId, String search, int page) {
        var context = authorization.require(caller, contextId, false);
        return areas.list(scope(context), search, page, now());
    }
    /** Areas with their responsible wardens; an association sees only its own wardens, the system level all of them. */
    @Transactional(readOnly = true)
    public AreaPage areasWithWardens(AdminCaller caller, UUID contextId, String search, int page) {
        var context = authorization.require(caller, contextId, false);
        var scope = scope(context);
        var now = now();
        var result = areas.list(scope, search, page, now);
        var ids = result.items().stream().map(AreaManagement.View::id).toList();
        var rows = List.<TerritorialAuthorization>of();
        if (!ids.isEmpty()) {
            var query = em.createQuery("select t from TerritorialAuthorization t join fetch t.area a join fetch t.assignment r"
                            + " join fetch r.user u join fetch r.organization where a.id in :areas and t.revokedAt is null"
                            + " and (t.validUntil is null or t.validUntil > :now)" + (scope == null ? "" : " and r.organization.id = :organization")
                            + " order by u.displayName, t.validFrom, t.id", TerritorialAuthorization.class)
                    .setParameter("areas", ids).setParameter("now", now);
            if (scope != null) query.setParameter("organization", scope);
            rows = query.getResultList();
        }
        var jurisdictions = rows.isEmpty() ? List.<AreaJurisdiction>of()
                : em.createQuery("select j from AreaJurisdiction j where j.area.id in :areas and (j.validUntil is null or j.validUntil > :now)",
                        AreaJurisdiction.class).setParameter("areas", ids).setParameter("now", now).getResultList();
        var byArea = new HashMap<UUID, List<AreaWarden>>();
        for (var t : rows) {
            var view = view(t, jurisdictions, now);
            byArea.computeIfAbsent(t.getArea().getId(), id -> new ArrayList<>()).add(new AreaWarden(view.id(), view.version(),
                    view.warden(), view.organization(), view.validFrom(), view.validUntil(), view.status()));
        }
        return new AreaPage(result.items().stream().map(a -> new AreaRow(a.id(), a.version(), a.name(), a.jurisdiction(),
                List.copyOf(byArea.getOrDefault(a.id(), List.of())))).toList(), result.page(), result.hasNext());
    }
    @Transactional(readOnly = true)
    public List<AreaManagement.JurisdictionView> jurisdictions(AdminCaller caller, UUID contextId, UUID areaId) {
        var context = authorization.require(caller, contextId, false);
        return areas.history(areaId, scope(context));
    }
    @Transactional(readOnly = true)
    public AreaManagement.Guide guide(AdminCaller caller, UUID contextId, UUID jurisdiction) {
        var context = authorization.require(caller, contextId, false);
        authorization.association(context);
        return areas.guide(scope(context), jurisdiction, now());
    }

    public AreaManagement.Guide saveGuide(AdminCaller caller, UUID contextId, UUID jurisdiction,
            AreaManagement.Guide guide, String reason) {
        var context = authorization.require(caller, contextId, true);
        authorization.association(context);
        var change = areas.saveGuide(scope(context), jurisdiction, guide, now());
        record(context, context.getOrganization(), null, AREA_UPDATED, reason,
                event -> event.linkArea(change.jurisdiction().getArea(), change.jurisdiction()));
        return change.guide();
    }

    @Transactional(readOnly = true)
    public AreaManagement.Schedule schedule(AdminCaller caller, UUID contextId, UUID jurisdiction) {
        var context = authorization.require(caller, contextId, false);
        authorization.association(context);
        return areas.schedule(scope(context), jurisdiction, now());
    }

    public AreaManagement.EventView publishEvent(AdminCaller caller, UUID contextId, UUID jurisdiction,
            AreaManagement.Notice notice, String reason) {
        var context = authorization.require(caller, contextId, true);
        authorization.association(context);
        return auditEvent(context, areas.publish(scope(context), jurisdiction, notice, now()), reason);
    }

    public AreaManagement.EventView withdrawEvent(AdminCaller caller, UUID contextId, UUID jurisdiction,
            UUID eventId, Long version, String reason) {
        var context = authorization.require(caller, contextId, true);
        authorization.association(context);
        return auditEvent(context, areas.withdraw(scope(context), jurisdiction, eventId, version, now()), reason);
    }

    private AreaManagement.EventView auditEvent(RoleAssignment context, AreaManagement.ScheduleChange change, String reason) {
        record(context, context.getOrganization(), null, AREA_UPDATED, reason,
                event -> event.linkArea(change.jurisdiction().getArea(), change.jurisdiction()));
        return change.event();
    }

    public AreaManagement.View createArea(AdminCaller caller, UUID contextId, AreaManagement.Create request, String reason) {
        var context = authorization.require(caller, contextId, true); authorization.system(context);
        var result = areas.create(request, now());
        record(context, null, null, AREA_CREATED, reason, event -> event.linkArea(result.area(), null));
        return result.view();
    }
    public AreaManagement.View updateArea(AdminCaller caller, UUID contextId, UUID id, AreaManagement.Update request, String reason) {
        var context = authorization.require(caller, contextId, true); authorization.system(context);
        var result = areas.update(id, request, now());
        record(context, null, null, AREA_UPDATED, reason, event -> event.linkArea(result.area(), null));
        return result.view();
    }
    public AreaManagement.View assignJurisdiction(AdminCaller caller, UUID contextId, UUID id,
            AreaManagement.AssignJurisdiction request, String reason) {
        var context = authorization.require(caller, contextId, true); authorization.system(context);
        var result = areas.assignJurisdiction(id, request, now());
        record(context, result.jurisdiction().getOrganization(), null, JURISDICTION_ASSIGNED, reason,
                event -> event.linkArea(result.area(), result.jurisdiction()));
        return result.view();
    }

    /** Wardens of the selected association whose role has not ended; the source for a new authorization. */
    @Transactional(readOnly = true)
    public AdminViews.Page<AdminViews.Assignment> wardens(AdminCaller caller, UUID contextId, int page) {
        var context = authorization.require(caller, contextId, false); authorization.association(context);
        var rows = em.createQuery("select r from RoleAssignment r join fetch r.user u join fetch r.organization"
                        + " where r.organization.id = :organization and r.role = :role and r.revokedAt is null"
                        + " and (r.validUntil is null or r.validUntil > :now) order by u.displayName, r.id", RoleAssignment.class)
                .setParameter("organization", context.getOrganization().getId()).setParameter("role", Role.WARDEN)
                .setParameter("now", now()).setFirstResult(offset(page)).setMaxResults(51).getResultList();
        return new AdminViews.Page<>(rows.stream().limit(50).map(r -> new AdminViews.Assignment(r.getId(), r.getVersion(),
                new AdminViews.UserSummary(r.getUser().getId(), r.getUser().getDisplayName()),
                new OrganizationManagement.ParentView(r.getOrganization().getId(), r.getOrganization().getName()),
                r.getRole(), r.getValidFrom(), r.getValidUntil(), r.getRevokedAt())).toList(), page, rows.size() > 50);
    }

    @Transactional(readOnly = true)
    public AdminViews.Page<Authorization> authorizations(AdminCaller caller, UUID contextId, int page) {
        var context = authorization.require(caller, contextId, false);
        var scope = scope(context);
        var query = em.createQuery("select t from TerritorialAuthorization t join fetch t.area join fetch t.assignment r"
                        + " join fetch r.user join fetch r.organization" + (scope == null ? "" : " where r.organization.id = :organization")
                        + " order by t.validFrom desc, t.id", TerritorialAuthorization.class)
                .setFirstResult(offset(page)).setMaxResults(51);
        if (scope != null) query.setParameter("organization", scope);
        var rows = query.getResultList();
        var now = now();
        var shown = rows.stream().limit(50).toList();
        var jurisdictions = shown.isEmpty() ? List.<AreaJurisdiction>of()
                : em.createQuery("select j from AreaJurisdiction j where j.area in :areas and (j.validUntil is null or j.validUntil > :now)",
                        AreaJurisdiction.class).setParameter("areas", shown.stream().map(TerritorialAuthorization::getArea).distinct().toList())
                .setParameter("now", now).getResultList();
        return new AdminViews.Page<>(shown.stream().map(t -> view(t, jurisdictions, now)).toList(), page, rows.size() > 50);
    }

    public Authorization grant(AdminCaller caller, UUID contextId, Grant request) {
        var context = authorization.require(caller, contextId, true); authorization.association(context);
        var organization = context.getOrganization();
        if (request.assignmentId() == null) throw new IllegalArgumentException("Ribočuvar je obavezan.");
        if (request.areaId() == null) throw new IllegalArgumentException("Područje je obavezno.");
        var assignment = em.find(RoleAssignment.class, request.assignmentId());
        // A warden of another association is reported exactly like a missing one.
        if (assignment == null || assignment.getRole() != Role.WARDEN || !sameOrganization(assignment, organization))
            throw new EntityNotFoundException("Ribočuvar nije dostupan.");
        var area = em.find(FishingArea.class, request.areaId());
        if (area == null) throw new EntityNotFoundException("Područje nije dostupno.");
        var now = now();
        var start = request.validFrom() == null ? now : request.validFrom();
        if (start.isBefore(now)) throw new IllegalArgumentException("Ovlaštenje ne može djelovati retroaktivno.");
        if (assignment.getRevokedAt() != null || start.isBefore(assignment.getValidFrom())
                || (assignment.getValidUntil() != null && !start.isBefore(assignment.getValidUntil())))
            throw new IllegalArgumentException("Uloga ribočuvara ne važi na početku ovlaštenja.");
        var own = em.createQuery("select j from AreaJurisdiction j where j.area = :area and j.organization = :organization",
                AreaJurisdiction.class).setParameter("area", area).setParameter("organization", organization).getResultList();
        // An area the association never managed is reported exactly like a missing one.
        if (own.isEmpty()) throw new EntityNotFoundException("Područje nije dostupno.");
        if (own.stream().noneMatch(j -> j.includes(start)))
            throw new IllegalArgumentException("Područje nije u nadležnosti udruženja na početku ovlaštenja.");
        var created = new TerritorialAuthorization(assignment, area, start, request.validUntil());
        var overlapping = em.createQuery("select count(t) from TerritorialAuthorization t where t.assignment = :assignment and t.area = :area"
                        + " and t.revokedAt is null and (t.validUntil is null or t.validUntil > :start)"
                        + (request.validUntil() == null ? "" : " and t.validFrom < :end"), Long.class)
                .setParameter("assignment", assignment).setParameter("area", area).setParameter("start", start);
        if (request.validUntil() != null) overlapping.setParameter("end", request.validUntil());
        if (overlapping.getSingleResult() > 0)
            throw new IllegalStateException("Ribočuvar već ima ovlaštenje za ovo područje u tom periodu.");
        em.persist(created); em.flush();
        record(context, organization, assignment, TERRITORY_GRANTED, request.reason(), event -> event.linkTerritory(created));
        return view(created, jurisdictionsOf(area, now), now);
    }

    public Authorization revoke(AdminCaller caller, UUID contextId, UUID id, AdminViews.Revoke request) {
        var context = authorization.require(caller, contextId, true); authorization.association(context);
        var target = em.find(TerritorialAuthorization.class, id, LockModeType.PESSIMISTIC_WRITE);
        if (target == null || !sameOrganization(target.getAssignment(), context.getOrganization()))
            throw new EntityNotFoundException("Ovlaštenje nije dostupno.");
        if (request.version() == null || !request.version().equals(target.getVersion()))
            throw new OptimisticLockException("Podaci su promijenjeni. Osvježite pregled.");
        var now = now();
        target.revoke(now); em.flush();
        record(context, context.getOrganization(), target.getAssignment(), TERRITORY_REVOKED, request.reason(), event -> event.linkTerritory(target));
        return view(target, jurisdictionsOf(target.getArea(), now), now);
    }

    /** Audit columns are insert-only, so every relation is linked before the event is persisted. */
    private void record(RoleAssignment actor, Organization organization, RoleAssignment warden,
            AdministrationEvent.Action action, String reason, java.util.function.Consumer<AdministrationEvent> link) {
        var event = new AdministrationEvent(actor.getUser(), organization, warden == null ? null : warden.getUser(),
                warden, null, action, reason, now());
        link.accept(event);
        em.persist(event);
        em.flush();
    }
    private List<AreaJurisdiction> jurisdictionsOf(FishingArea area, Instant now) {
        return em.createQuery("select j from AreaJurisdiction j where j.area = :area and (j.validUntil is null or j.validUntil > :now)",
                AreaJurisdiction.class).setParameter("area", area).setParameter("now", now).getResultList();
    }
    private Authorization view(TerritorialAuthorization t, List<AreaJurisdiction> jurisdictions, Instant now) {
        var assignment = t.getAssignment();
        var organization = assignment.getOrganization();
        return new Authorization(t.getId(), t.getVersion(), assignment.getId(),
                new AdminViews.UserSummary(assignment.getUser().getId(), assignment.getUser().getDisplayName()),
                new AreaManagement.OrganizationView(organization.getId(), organization.getName()),
                new AreaSummary(t.getArea().getId(), t.getArea().getName()),
                t.getValidFrom(), t.getValidUntil(), t.getRevokedAt(), status(t, jurisdictions, now));
    }
    /** The role and the jurisdiction are evaluated at the moment the authorization is, or becomes, usable. */
    private String status(TerritorialAuthorization t, List<AreaJurisdiction> jurisdictions, Instant now) {
        if (t.getRevokedAt() != null) return "REVOKED";
        if (t.getValidUntil() != null && !now.isBefore(t.getValidUntil())) return "EXPIRED";
        var at = now.isBefore(t.getValidFrom()) ? t.getValidFrom() : now;
        var assignment = t.getAssignment();
        if (!assignment.isActiveAt(at)) return "ROLE_INACTIVE";
        if (jurisdictions.stream().noneMatch(j -> j.getArea().getId().equals(t.getArea().getId())
                && j.getOrganization().getId().equals(assignment.getOrganization().getId()) && j.includes(at))) return "NO_JURISDICTION";
        return now.isBefore(t.getValidFrom()) ? "SCHEDULED" : "ACTIVE";
    }
    private boolean sameOrganization(RoleAssignment assignment, Organization organization) {
        return assignment.getOrganization() != null && assignment.getOrganization().getId().equals(organization.getId());
    }
    private UUID scope(RoleAssignment context) {
        return context.getRole() == Role.SYSTEM_ADMIN ? null : context.getOrganization().getId();
    }
    private int offset(int page) {
        if (page < 0 || page > 10000) throw new IllegalArgumentException("Neispravna stranica.");
        return page * 50;
    }
    private Instant now() { return clock.instant().truncatedTo(ChronoUnit.MICROS); }
}
