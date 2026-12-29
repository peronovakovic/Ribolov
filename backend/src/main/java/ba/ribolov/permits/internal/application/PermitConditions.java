package ba.ribolov.permits.internal.application;

import ba.ribolov.billing.api.MembershipStanding;
import ba.ribolov.people.model.IdentityStatus;
import ba.ribolov.people.model.Person;
import ba.ribolov.permits.internal.domain.PermitProduct;
import ba.ribolov.permits.internal.domain.PermitRequest;
import ba.ribolov.permits.internal.domain.PermitRequest.StartMode;
import ba.ribolov.permits.internal.domain.PermitRequest.Status;
import ba.ribolov.permits.internal.domain.ProductVersion;
import ba.ribolov.permits.internal.domain.RequestedPeriod;
import ba.ribolov.permits.model.Permit;
import ba.ribolov.rules.api.FishingBans;
import ba.ribolov.waters.model.AreaJurisdiction;
import ba.ribolov.waters.model.FishingArea;
import jakarta.persistence.EntityManager;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.List;
import org.springframework.stereotype.Component;

/**
 * The conditions of a permit, the same for a request entered by staff and one sent by the person: the offer, the period,
 * the jurisdiction over every area, fishing bans, membership when the product requires it, the identity check of the
 * person and an existing permit or open request of the same product. Runs in the transaction of the calling use case.
 */
@Component
class PermitConditions {
    static final ZoneId BUSINESS_ZONE = PermitRequest.BUSINESS_ZONE;
    private static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("dd.MM.yyyy.");
    private static final DateTimeFormatter MOMENT = DateTimeFormatter.ofPattern("dd.MM.yyyy. 'u' HH:mm").withZone(BUSINESS_ZONE);

    enum Phase { ENTRY, APPROVAL, ISSUE }
    /** Whom the reasons address: staff, or the person the permit is for. */
    enum Reader { STAFF, HOLDER }
    record Draft(Person person, ProductVersion version, RequestedPeriod period) {}

    private final EntityManager em;
    private final MembershipStanding standing;
    private final FishingBans bans;
    private final Clock clock;
    PermitConditions(EntityManager em, MembershipStanding standing, FishingBans bans, Clock clock) {
        this.em = em; this.standing = standing; this.bans = bans; this.clock = clock;
    }

    /** The product version offered on the first day and the period, after the checks made on entry. */
    Draft draft(Person person, PermitProduct product, LocalDate firstDay, LocalDate lastDay, Reader reader) {
        if (product.isRetired()) throw new IllegalStateException("Dozvola je povučena iz prodaje.");
        if (firstDay == null) throw new IllegalArgumentException("Unesite prvi dan dozvole.");
        if (firstDay.isBefore(today()))
            throw new IllegalArgumentException("Dozvola ne može važiti unazad. Prvi dan može biti najranije današnji.");
        var version = offeredOn(product, firstDay);
        var period = RequestedPeriod.of(version, firstDay, lastDay, today());
        if (version.getValidUntil() != null && period.endDay().isAfter(version.getValidUntil()))
            throw new IllegalStateException("Ponuda ove dozvole traje do " + version.getValidUntil().minusDays(1).format(DAY)
                    + ", pa dozvola ne može važiti duže.");
        var draft = new Draft(person, version, period);
        refuse(blockers(draft, Phase.ENTRY, reader));
        return draft;
    }

    /** The published version offered on the day: the latest one that starts by then, unless its own offer has ended. */
    private ProductVersion offeredOn(PermitProduct product, LocalDate day) {
        var offered = em.createQuery("select v from ProductVersion v where v.product = :product and v.publishedAt is not null"
                        + " and v.validFrom <= :day order by v.validFrom desc, v.id", ProductVersion.class)
                .setParameter("product", product).setParameter("day", day).setMaxResults(1).getResultStream().findFirst()
                .filter(version -> version.getValidUntil() == null || day.isBefore(version.getValidUntil()));
        return offered.orElseThrow(() -> new IllegalStateException("Ova dozvola nije u ponudi za " + day.format(DAY)));
    }

    List<String> blockers(PermitRequest request, Phase phase) {
        var period = new RequestedPeriod(request.getStartMode(), request.getFirstDay(), request.endDay());
        return blockers(new Draft(request.getPerson(), request.getProductVersion(), period), phase, Reader.STAFF);
    }

    /** Every reason why the request cannot go on now; empty when it can. */
    private List<String> blockers(Draft draft, Phase phase, Reader reader) {
        boolean own = reader == Reader.HOLDER;
        var result = new ArrayList<String>();
        var version = draft.version();
        var period = draft.period();
        var person = draft.person();
        var organization = version.getProduct().getOrganization();
        var now = now();
        Instant end = PermitRequest.midnight(period.endDay());
        Instant planned = PermitRequest.midnight(period.firstDay());
        // A permit starting today starts when it is issued; until then the check covers the rest of its period from now.
        Instant start = period.startMode() == StartMode.AT_ISSUE && now.isAfter(planned) ? now : planned;
        if (phase != Phase.ISSUE && version.getProduct().isRetired()) result.add("Dozvola je povučena iz prodaje.");
        if (period.startMode() == StartMode.ON_DATE && planned.isBefore(now))
            result.add("Prvi dan dozvole je prošao. Potreban je novi zahtjev s kasnijim početkom.");
        else if (!end.isAfter(now)) result.add("Period dozvole je istekao. Potreban je novi zahtjev.");
        if (phase != Phase.ENTRY && person.getIdentityStatus() != IdentityStatus.VERIFIED)
            result.add("Identitet osobe nije provjeren. Provjerite ga u podacima o osobi.");
        if (start.isBefore(end)) {
            for (var area : uncovered(organization, version.getAreas(), start, end))
                result.add("Udruženje nema nadležnost nad područjem „" + area.getName() + "” za cijeli period dozvole.");
            for (var ban : bans.blocking(version.getAreas(), start, end))
                result.add("Ribolov je zabranjen na području „" + ban.areaName() + "” od " + MOMENT.format(ban.from())
                        + (ban.until() == null ? " do daljnjeg" : " do " + MOMENT.format(ban.until())) + ". Razlog: " + ban.reason());
        }
        if (version.isMembershipRequired() && !standing.activeThroughout(person, organization, period.firstDay(), period.endDay()))
            result.add("Dozvola traži aktivno članstvo u udruženju za cijeli period (" + period.label() + "). " + (own ? "Nemate" : "Osoba nema") + " odobreno članstvo s plaćenom članarinom ili oslobođenjem za taj period.");
        // DOZ-09: one permit of a product for a person at a time; a revoked permit no longer counts.
        var existing = em.createQuery("select p from Permit p where p.person = :person and p.product = :product and p.startsAt < :end"
                        + " and p.endsAt > :start and p.revokedAt is null order by p.startsAt", Permit.class)
                .setParameter("person", person).setParameter("product", version.getProduct()).setParameter("start", start)
                .setParameter("end", end).setMaxResults(1).getResultStream().findFirst();
        existing.ifPresent(permit -> result.add((own ? "Već imate dozvolu " : "Osoba već ima dozvolu ") + permit.getNumber() + " ove vrste od " + MOMENT.format(permit.getStartsAt())
                + " do " + MOMENT.format(permit.getEndsAt()) + "."));
        if (phase == Phase.ENTRY) {
            long open = em.createQuery("select count(r) from PermitRequest r where r.person = :person and r.productVersion.product = :product"
                            + " and r.status in :open and r.firstDay < :endDay and r.endsAt > :start", Long.class)
                    .setParameter("person", person).setParameter("product", version.getProduct())
                    .setParameter("open", List.of(Status.SUBMITTED, Status.APPROVED)).setParameter("endDay", period.endDay())
                    .setParameter("start", planned).getSingleResult();
            if (open > 0) result.add((own ? "Već imate" : "Za osobu već postoji") + " otvoren zahtjev za ovu dozvolu u tom periodu.");
        }
        return result;
    }

    /** Areas of the coverage that the issuer does not manage without a gap from the start to the end. */
    private List<FishingArea> uncovered(ba.ribolov.organizations.model.Organization organization, Collection<FishingArea> areas, Instant start, Instant end) {
        var jurisdictions = em.createQuery("select j from AreaJurisdiction j where j.organization = :organization and j.area in :areas"
                + " order by j.validFrom, j.id", AreaJurisdiction.class).setParameter("organization", organization).setParameter("areas", areas).getResultList();
        var result = new ArrayList<FishingArea>();
        for (var area : areas.stream().sorted(Comparator.comparing(FishingArea::getName)).toList()) {
            Instant covered = start;
            for (var jurisdiction : jurisdictions) {
                if (!jurisdiction.getArea().getId().equals(area.getId())) continue;
                if (jurisdiction.getValidFrom().isAfter(covered)) break;
                if (jurisdiction.getValidUntil() == null) { covered = null; break; }
                if (jurisdiction.getValidUntil().isAfter(covered)) covered = jurisdiction.getValidUntil();
            }
            if (covered != null && covered.isBefore(end)) result.add(area);
        }
        return result;
    }

    static void refuse(List<String> blockers) {
        if (!blockers.isEmpty()) throw new IllegalStateException(blockers.get(0));
    }

    static PermitRequests.ProductView product(ProductVersion version) {
        return new PermitRequests.ProductView(version.getProduct().getId(), version.getId(), version.getName(), version.getPurpose(), version.getDuration(),
                version.isMembershipRequired(), version.getAreas().stream().sorted(Comparator.comparing(FishingArea::getName).thenComparing(FishingArea::getId))
                .map(area -> new PermitRequests.AreaView(area.getId(), area.getName())).toList());
    }
    static String money(BigDecimal amount) { return amount.setScale(2, RoundingMode.UNNECESSARY).toPlainString(); }
    LocalDate today() { return LocalDate.ofInstant(clock.instant(), BUSINESS_ZONE); }
    Instant now() { return clock.instant().truncatedTo(ChronoUnit.MICROS); }
}
