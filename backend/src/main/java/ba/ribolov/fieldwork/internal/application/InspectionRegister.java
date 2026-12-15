package ba.ribolov.fieldwork.internal.application;

import ba.ribolov.access.api.OperationalAccess;
import ba.ribolov.access.api.Role;
import ba.ribolov.access.model.RoleAssignment;
import ba.ribolov.fieldwork.internal.domain.Inspection;
import ba.ribolov.fieldwork.internal.domain.Inspection.Document;
import ba.ribolov.fieldwork.internal.domain.Inspection.Finding;
import ba.ribolov.fieldwork.internal.domain.Inspection.Irregularity;
import ba.ribolov.fieldwork.internal.domain.Inspection.LocationMethod;
import ba.ribolov.fieldwork.internal.domain.Inspection.NumberSource;
import ba.ribolov.fieldwork.internal.domain.Inspection.Outcome;
import ba.ribolov.fieldwork.internal.domain.InspectionSupplement;
import ba.ribolov.fieldwork.internal.domain.InspectionSupplement.Kind;
import ba.ribolov.permits.api.PermitChecks;
import ba.ribolov.permits.api.PermitChecks.Verdict;
import jakarta.persistence.EntityManager;
import jakarta.persistence.EntityNotFoundException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Inspections recorded by the wardens of an association (KON-01 to KON-04). A warden saves an inspection in an area
 * assigned to it and sees its own; the administrator of the association sees them all. Operators have no access to
 * inspections. A saved inspection never changes; both may add a supplement to it.
 */
@Service
@Transactional
public class InspectionRegister {
    private static final Set<Role> WARDEN = Set.of(Role.WARDEN);
    private static final Set<Role> READERS = Set.of(Role.WARDEN, Role.ASSOCIATION_ADMIN);
    /** A check older than this is repeated before its inspection is saved. */
    static final Duration CHECK_AGE = Duration.ofHours(1);
    private static final int PAGE = 50;

    public record AreaView(UUID id, String name) {}
    public record PermitView(UUID id, String number, String holder) {}
    /** {@code author} is null for a warden, who does not see the staff accounts of the association. */
    public record SupplementView(UUID id, Kind kind, String author, String text, Instant addedAt) {}
    /** {@code number} is the number shown by the person, also when the association has not issued it. */
    public record InspectionView(UUID id, Instant recordedAt, String inspector, AreaView area, LocationMethod locationMethod, Document document,
                                 String number, NumberSource numberSource, PermitView permit, Verdict verdict, Instant checkedAt,
                                 Finding finding, Irregularity irregularity, String note, List<SupplementView> supplements) {}
    public record Page<T>(List<T> items, int page, boolean hasNext) {}
    /**
     * An inspection to save. {@code id} is chosen by the client before the first attempt. For a PERMIT, {@code checkedAt}
     * and {@code verdict} repeat what the check showed to the warden; the server works the verdict out again.
     */
    public record Save(UUID id, UUID areaId, Document document, String number, NumberSource numberSource, Instant checkedAt, Verdict verdict,
                       Finding finding, Irregularity irregularity, String note) {
        public Save {
            number = number == null || number.isBlank() ? null : number.strip();
            checkedAt = checkedAt == null ? null : checkedAt.truncatedTo(ChronoUnit.MICROS);
        }
    }
    public record Supplement(UUID id, String text) {}
    /** {@code created} is false when the same record had already been saved and is only returned again. */
    public record Saved(InspectionView inspection, boolean created) {}

    private final EntityManager em;
    private final OperationalAccess access;
    private final PermitChecks checks;
    private final Clock clock;
    public InspectionRegister(EntityManager em, OperationalAccess access, PermitChecks checks, Clock clock) {
        this.em = em; this.access = access; this.checks = checks; this.clock = clock;
    }

    /** The latest first: for a warden its own inspections, for the administrator all of the association. */
    @Transactional(readOnly = true)
    public Page<InspectionView> list(OperationalAccess.Caller caller, UUID contextId, Finding finding, int page) {
        var context = reader(caller, contextId);
        if (page < 0 || page > 10000) throw new IllegalArgumentException("Neispravna stranica.");
        boolean warden = context.getRole() == Role.WARDEN;
        var query = em.createQuery("select i from Inspection i join fetch i.inspector join fetch i.area left join fetch i.permit"
                        + " where i.organization = :organization" + (warden ? " and i.inspector = :inspector" : "")
                        + (finding == null ? "" : " and i.finding = :finding") + " order by i.recordedAt desc, i.id", Inspection.class)
                .setParameter("organization", context.getOrganization()).setFirstResult(page * PAGE).setMaxResults(PAGE + 1);
        if (warden) query.setParameter("inspector", context.getUser());
        if (finding != null) query.setParameter("finding", finding);
        var found = query.getResultList();
        return new Page<>(views(found.stream().limit(PAGE).toList(), context), page, found.size() > PAGE);
    }

    /**
     * KON-01: saves a confirmed inspection, now and in an area assigned to the warden. SIN-02: the same inspection sent
     * again returns the one already saved; the same identifier with another content is refused.
     */
    public Saved save(OperationalAccess.Caller caller, UUID contextId, Save request) {
        var scope = access.requireScope(caller, contextId, WARDEN);
        var context = scope.assignment();
        if (request == null || request.id() == null) throw new IllegalArgumentException("Nedostaje oznaka kontrole. Osvježite stranicu i ponovite unos.");
        if (request.document() == null) throw new IllegalArgumentException("Izaberite šta je ribolovac predočio.");
        var outcome = new Outcome(request.finding(), request.irregularity(), request.note());
        var earlier = own(context, request.id());
        if (earlier.isPresent()) {
            if (!same(earlier.get(), request, outcome)) throw new IllegalStateException("Ova kontrola je već sačuvana s drugim sadržajem. "
                    + "Pogledajte je među svojim kontrolama i ispravku dodajte kao dopunu.");
            return new Saved(view(earlier.get(), context), false);
        }
        var authorization = access.requireArea(scope, request.areaId());
        var now = now();
        var inspection = switch (request.document()) {
            case PERMIT -> {
                var checkedAt = request.checkedAt();
                if (checkedAt == null || request.verdict() == null) throw new IllegalArgumentException("Prvo provjerite dozvolu, pa sačuvajte kontrolu.");
                if (checkedAt.isAfter(now)) throw new IllegalArgumentException("Vrijeme provjere je neispravno. Ponovite provjeru.");
                if (checkedAt.isBefore(now.minus(CHECK_AGE)))
                    throw new IllegalStateException("Od provjere dozvole je prošlo više od sat vremena. Ponovite provjeru, pa sačuvajte kontrolu.");
                var checked = checks.checkAt(context.getOrganization(), request.number(), authorization.getArea(), checkedAt)
                        .orElseThrow(() -> new EntityNotFoundException("Dozvola s tim brojem nije pronađena među dozvolama udruženja."));
                // The record keeps what the warden saw, so it must be what the data of that moment say.
                if (checked.verdict() != request.verdict()) throw new IllegalStateException("Rezultat provjere se u međuvremenu promijenio. Ponovite provjeru.");
                yield Inspection.ofPermit(request.id(), authorization, checked.permit(), checked.verdict(), checkedAt, request.numberSource(), outcome, now);
            }
            case UNKNOWN_NUMBER -> {
                if (checks.checkAt(context.getOrganization(), request.number(), authorization.getArea(), now).isPresent())
                    throw new IllegalStateException("Dozvola s tim brojem sada postoji u evidenciji. Ponovite provjeru.");
                yield Inspection.ofUnknownNumber(request.id(), authorization, request.number(), request.numberSource(), outcome, now);
            }
            case OLD_DOCUMENT, NOT_PRESENTED -> {
                if (request.number() != null || request.numberSource() != null)
                    throw new IllegalArgumentException("Broj se navodi samo uz provjerenu dozvolu.");
                yield Inspection.withoutPermit(request.id(), authorization, request.document(), outcome, now);
            }
        };
        em.persist(inspection);
        em.flush();
        return new Saved(view(inspection, context), true);
    }

    /** KON-04: the warden supplements its own inspection, the administrator adds a note to one of the association. */
    public Saved supplement(OperationalAccess.Caller caller, UUID contextId, UUID inspectionId, Supplement request) {
        var context = reader(caller, contextId);
        if (request == null || request.id() == null) throw new IllegalArgumentException("Nedostaje oznaka dopune. Osvježite stranicu i ponovite unos.");
        // An inspection of another warden or association is reported exactly like a missing one.
        var inspection = (context.getRole() == Role.WARDEN ? own(context, inspectionId) : ofAssociation(context, inspectionId))
                .orElseThrow(() -> new EntityNotFoundException("Kontrola nije dostupna."));
        var supplement = new InspectionSupplement(request.id(), inspection, context, request.text(), now());
        var earlier = em.createQuery("select s from InspectionSupplement s where s.id = :id and s.inspection = :inspection", InspectionSupplement.class)
                .setParameter("id", request.id()).setParameter("inspection", inspection).getResultStream().findFirst();
        if (earlier.isPresent()) {
            if (earlier.get().getKind() != supplement.getKind() || !earlier.get().getText().equals(supplement.getText()))
                throw new IllegalStateException("Ova dopuna je već sačuvana s drugim sadržajem. Osvježite pregled.");
            return new Saved(view(inspection, context), false);
        }
        em.persist(supplement);
        em.flush();
        return new Saved(view(inspection, context), true);
    }

    /** A warden without an area in effect reads nothing, as in the check of permits. */
    private RoleAssignment reader(OperationalAccess.Caller caller, UUID contextId) {
        var scope = access.requireScope(caller, contextId, READERS);
        if (scope.assignment().getRole() == Role.WARDEN && scope.areaIds().isEmpty())
            throw new AccessDeniedException("Trenutno nemate dodijeljeno područje.");
        return scope.assignment();
    }
    private Optional<Inspection> own(RoleAssignment context, UUID id) {
        return ofAssociation(context, id).filter(inspection -> inspection.getInspector().getId().equals(context.getUser().getId()));
    }
    private Optional<Inspection> ofAssociation(RoleAssignment context, UUID id) {
        return em.createQuery("select i from Inspection i join fetch i.inspector join fetch i.area left join fetch i.permit"
                        + " where i.id = :id and i.organization = :organization", Inspection.class)
                .setParameter("id", id).setParameter("organization", context.getOrganization()).getResultStream().findFirst();
    }
    private static boolean same(Inspection saved, Save request, Outcome outcome) {
        boolean permit = saved.getDocument() == Document.PERMIT;
        return saved.getDocument() == request.document() && saved.getArea().getId().equals(request.areaId())
                && Objects.equals(saved.getNumber(), request.number()) && saved.getNumberSource() == request.numberSource()
                && (!permit || saved.getVerdict() == request.verdict() && saved.getCheckedAt().equals(request.checkedAt()))
                && saved.getFinding() == outcome.finding() && saved.getIrregularity() == outcome.irregularity()
                && Objects.equals(saved.getNote(), outcome.note());
    }

    private InspectionView view(Inspection inspection, RoleAssignment context) { return views(List.of(inspection), context).get(0); }
    private List<InspectionView> views(List<Inspection> inspections, RoleAssignment context) {
        if (inspections.isEmpty()) return List.of();
        // The accounts of the association's staff stay hidden from a warden, also by the row policies.
        boolean staff = context.getRole() == Role.ASSOCIATION_ADMIN;
        Map<UUID, List<SupplementView>> supplements = em.createQuery("select s from InspectionSupplement s"
                        + (staff ? " join fetch s.author a join fetch a.user" : "") + " where s.inspection in :inspections order by s.addedAt, s.id",
                        InspectionSupplement.class).setParameter("inspections", inspections).getResultStream()
                .collect(Collectors.groupingBy(supplement -> supplement.getInspection().getId(), Collectors.mapping(supplement ->
                        new SupplementView(supplement.getId(), supplement.getKind(), staff ? supplement.getAuthor().getUser().getDisplayName() : null,
                                supplement.getText(), supplement.getAddedAt()), Collectors.toList())));
        return inspections.stream().map(inspection -> {
            var permit = inspection.getPermit();
            return new InspectionView(inspection.getId(), inspection.getRecordedAt(), inspection.getInspector().getDisplayName(),
                    new AreaView(inspection.getArea().getId(), inspection.getArea().getName()), inspection.getLocationMethod(), inspection.getDocument(),
                    inspection.getNumber(), inspection.getNumberSource(), permit == null ? null : new PermitView(permit.getId(), permit.getNumber(),
                    permit.getHolderFirstName() + " " + permit.getHolderLastName()), inspection.getVerdict(), inspection.getCheckedAt(),
                    inspection.getFinding(), inspection.getIrregularity(), inspection.getNote(), supplements.getOrDefault(inspection.getId(), List.of()));
        }).toList();
    }
    private Instant now() { return clock.instant().truncatedTo(ChronoUnit.MICROS); }
}
