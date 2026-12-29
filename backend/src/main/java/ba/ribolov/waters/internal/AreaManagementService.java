package ba.ribolov.waters.internal;

import ba.ribolov.organizations.model.Organization;
import ba.ribolov.organizations.model.OrganizationType;
import ba.ribolov.waters.api.AreaManagement;
import ba.ribolov.waters.model.AreaJurisdiction;
import ba.ribolov.waters.model.AreaGuide;
import ba.ribolov.waters.model.AreaEvent;
import java.time.LocalDate;
import ba.ribolov.waters.model.FishingArea;
import jakarta.persistence.*;
import java.time.Instant;
import java.util.*;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.*;

@Service
@Transactional(propagation = Propagation.MANDATORY)
class AreaManagementService implements AreaManagement {
    private final EntityManager em;
    AreaManagementService(EntityManager em) { this.em = em; }

    public Page list(UUID scope, String search, int page, Instant now) {
        if (page < 0 || page > 10000) throw new IllegalArgumentException("Neispravna stranica.");
        String pattern = "%" + Objects.requireNonNullElse(search, "").strip().toLowerCase(Locale.ROOT)
                .replace("!", "!!").replace("%", "!%").replace("_", "!_") + "%";
        var query = em.createQuery("select a from FishingArea a where lower(a.name) like :search escape '!'"
                + (scope == null ? "" : " and exists (select j.id from AreaJurisdiction j where j.area = a and j.organization.id = :scope)")
                + " order by a.name, a.id", FishingArea.class)
                .setParameter("search", pattern).setFirstResult(page * 50).setMaxResults(51);
        if (scope != null) query.setParameter("scope", scope);
        var areas = query.getResultList();
        return new Page(areas.stream().limit(50).map(area -> view(area, scope, now)).toList(), page, areas.size() > 50);
    }

    public List<JurisdictionView> history(UUID areaId, UUID scope) {
        if (areaId == null) throw new IllegalArgumentException("Područje je obavezno.");
        var rows = jurisdictions(areaId, scope);
        // An area outside the caller's scope is indistinguishable from a missing one.
        if (rows.isEmpty() && (scope != null || em.find(FishingArea.class, areaId) == null))
            throw new EntityNotFoundException("Područje nije dostupno.");
        return rows.reversed().stream().limit(1000).map(this::jurisdictionView).toList();
    }

    private AreaJurisdiction current(UUID scope, UUID id, Instant now) {
        var period = em.find(AreaJurisdiction.class, id);
        if (period == null || !period.includes(now) || !period.getOrganization().getId().equals(scope))
            throw new EntityNotFoundException("Područje nije u trenutnoj nadležnosti udruženja.");
        return period;
    }

    private EventView eventView(AreaEvent event) {
        return new EventView(event.getId(), event.getVersion(), event.getKind(), event.getTitle(), event.getFirstDay(),
                event.getLastDay(), event.getStartsAt(), event.getDetails());
    }

    public Schedule schedule(UUID scope, UUID id, Instant now) {
        var period = current(scope, id, now);
        var today = LocalDate.ofInstant(now, AreaEvent.ZONE);
        var events = em.createQuery("""
                select e from AreaEvent e where e.jurisdiction = :period and e.withdrawn = false
                  and e.lastDay >= :today order by e.firstDay, e.startsAt, e.title, e.id
                """, AreaEvent.class).setParameter("period", period).setParameter("today", today).getResultList();
        return new Schedule(today, events.stream().map(this::eventView).toList());
    }

    public ScheduleChange publish(UUID scope, UUID id, Notice notice, Instant now) {
        var period = current(scope, id, now);
        if (notice == null) throw new IllegalArgumentException("Nedostaju podaci o događaju.");
        var event = new AreaEvent(period, notice.kind(), notice.title(), notice.firstDay(), notice.lastDay(),
                notice.time(), notice.details(), now);
        em.persist(event);
        em.flush();
        return new ScheduleChange(period, eventView(event));
    }

    public ScheduleChange withdraw(UUID scope, UUID id, UUID eventId, Long version, Instant now) {
        var period = current(scope, id, now);
        var event = em.find(AreaEvent.class, eventId);
        if (event == null || !period.getId().equals(event.getJurisdiction().getId()))
            throw new EntityNotFoundException("Događaj nije dostupan.");
        if (!event.getVersion().equals(version) || event.isWithdrawn())
            throw new OptimisticLockException("Događaj se promijenio. Osvježite kalendar.");
        event.withdraw();
        em.flush();
        return new ScheduleChange(period, eventView(event));
    }

    private Optional<AreaGuide> findGuide(AreaJurisdiction period) {
        return em.createQuery("select g from AreaGuide g where g.jurisdiction = :period", AreaGuide.class)
                .setParameter("period", period).getResultStream().findFirst();
    }

    private Guide guideView(AreaGuide guide) {
        return new Guide(guide.getVersion(), guide.getTitle(), guide.getKind(), guide.getLatitude(),
                guide.getLongitude(), guide.getDirections(), guide.getRules(), guide.isPublished());
    }

    public Guide guide(UUID scope, UUID id, Instant now) {
        var period = current(scope, id, now);
        return findGuide(period).map(this::guideView)
                .orElseGet(() -> new Guide(null, period.getArea().getName(), null, null, null, null, null, false));
    }

    public GuideChange saveGuide(UUID scope, UUID id, Guide request, Instant now) {
        var period = current(scope, id, now);
        if (request == null) throw new IllegalArgumentException("Nedostaju podaci za javni portal.");
        var guide = findGuide(period).orElseGet(() -> new AreaGuide(period));
        if (!Objects.equals(guide.getVersion(), request.version()))
            throw new OptimisticLockException("Podaci su promijenjeni. Osvježite pregled.");
        guide.edit(request.title(), request.kind(), request.latitude(), request.longitude(),
                request.directions(), request.rules(), request.published());
        if (guide.getVersion() == null) em.persist(guide);
        em.flush();
        return new GuideChange(period, guideView(guide));
    }

    public Mutation create(Create request, Instant now) {
        var area = new FishingArea(request.name());
        em.persist(area);
        em.flush();
        return new Mutation(area, null, view(area, null, now));
    }

    public Mutation update(UUID id, Update request, Instant now) {
        var area = require(id, LockModeType.NONE);
        version(area, request.version());
        area.rename(request.name());
        em.flush();
        return new Mutation(area, null, view(area, null, now));
    }

    public Mutation assignJurisdiction(UUID id, AssignJurisdiction request, Instant now) {
        var area = require(id, LockModeType.PESSIMISTIC_WRITE);
        version(area, request.version());
        if (request.organizationId() == null) throw new IllegalArgumentException("Udruženje je obavezno.");
        var organization = em.find(Organization.class, request.organizationId());
        if (organization == null) throw new EntityNotFoundException("Udruženje nije dostupno.");
        if (organization.getType() != OrganizationType.ASSOCIATION || !organization.isActive())
            throw new IllegalArgumentException("Nadležnost nad područjem može imati samo aktivno udruženje.");
        Instant effective = request.effectiveFrom() == null ? now : request.effectiveFrom();
        if (effective.isBefore(now)) throw new IllegalArgumentException("Nadležnost ne može djelovati retroaktivno.");
        var affected = em.createQuery("select j from AreaJurisdiction j where j.area = :area"
                        + " and (j.validUntil is null or j.validUntil > :effective) order by j.validFrom", AreaJurisdiction.class)
                .setParameter("area", area).setParameter("effective", effective).getResultList();
        for (var previous : affected) {
            if (previous.getValidFrom().isAfter(now)) throw new IllegalStateException("Već postoji zakazana promjena nadležnosti.");
            if (previous.getOrganization().getId().equals(organization.getId()))
                throw new IllegalArgumentException("Područje je u tom periodu već u nadležnosti odabranog udruženja.");
            previous.endAt(effective);
        }
        em.flush(); // Close the old period before inserting the new one.
        var jurisdiction = new AreaJurisdiction(area, organization, effective, request.validUntil(), request.basis());
        em.persist(jurisdiction);
        em.lock(area, LockModeType.PESSIMISTIC_FORCE_INCREMENT);
        em.flush();
        return new Mutation(area, jurisdiction, view(area, null, now));
    }

    private FishingArea require(UUID id, LockModeType lock) {
        if (id == null) throw new IllegalArgumentException("Područje je obavezno.");
        var area = em.find(FishingArea.class, id, lock);
        if (area == null) throw new EntityNotFoundException("Područje nije dostupno.");
        return area;
    }
    private void version(FishingArea area, Long expected) {
        if (expected == null || !expected.equals(area.getVersion()))
            throw new OptimisticLockException("Podaci su promijenjeni. Osvježite pregled.");
    }
    private List<AreaJurisdiction> jurisdictions(UUID areaId, UUID scope) {
        var query = em.createQuery("select j from AreaJurisdiction j join fetch j.organization where j.area.id = :area"
                + (scope == null ? "" : " and j.organization.id = :scope") + " order by j.validFrom, j.id", AreaJurisdiction.class)
                .setParameter("area", areaId);
        if (scope != null) query.setParameter("scope", scope);
        return query.getResultList();
    }
    private View view(FishingArea area, UUID scope, Instant now) {
        var rows = jurisdictions(area.getId(), scope);
        var shown = rows.stream().filter(j -> j.includes(now)).findFirst()
                .or(() -> rows.stream().filter(j -> j.getValidFrom().isAfter(now)).findFirst())
                .orElse(rows.isEmpty() ? null : rows.getLast());
        return new View(area.getId(), area.getVersion(), area.getName(), shown == null ? null : jurisdictionView(shown));
    }
    private JurisdictionView jurisdictionView(AreaJurisdiction jurisdiction) {
        var organization = jurisdiction.getOrganization();
        return new JurisdictionView(jurisdiction.getId(), new OrganizationView(organization.getId(), organization.getName()),
                jurisdiction.getValidFrom(), jurisdiction.getValidUntil(), jurisdiction.getBasis());
    }
}
