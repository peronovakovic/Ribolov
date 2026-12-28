package ba.ribolov.site.internal;

import ba.ribolov.access.api.PortalAccounts;
import ba.ribolov.rules.api.FishingBans;
import ba.ribolov.waters.model.AreaEvent;
import ba.ribolov.waters.model.AreaJurisdiction;
import jakarta.persistence.EntityManager;
import java.time.*;
import java.time.format.DateTimeParseException;
import java.util.*;
import java.util.stream.Collectors;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import static ba.ribolov.site.internal.AssociationSite.BUSINESS_ZONE;

@Service
@Transactional(readOnly = true)
public class FishingCalendar {
    public record Entry(UUID id, String kind, String title, LocalDate firstDay, LocalDate lastDay, Instant startsAt,
                        Instant until, String details, UUID areaId, String area, String association) {}
    public record Month(LocalDate today, String month, List<Entry> items) {}

    private final PortalAccounts accounts;
    private final EntityManager em;
    private final Clock clock;
    private final FishingBans bans;

    FishingCalendar(PortalAccounts accounts, EntityManager em, Clock clock, FishingBans bans) {
        this.accounts = accounts;
        this.em = em;
        this.clock = clock;
        this.bans = bans;
    }

    public Month calendar(PortalAccounts.Caller caller, String month) {
        accounts.requireSiteReader(caller);
        var now = clock.instant();
        var today = LocalDate.ofInstant(now, BUSINESS_ZONE);
        var current = YearMonth.from(today);
        YearMonth selected;
        try {
            selected = month == null ? current : YearMonth.parse(month);
        } catch (DateTimeParseException error) {
            throw new IllegalArgumentException("Mjesec unesite u obliku GGGG-MM.");
        }
        if (selected.isBefore(current) || selected.getYear() > 9998)
            throw new IllegalArgumentException("Izaberite tekući ili naredni mjesec.");
        var first = current.equals(selected) ? today : selected.atDay(1);
        var start = current.equals(selected) ? now : first.atStartOfDay(BUSINESS_ZONE).toInstant();
        var end = selected.plusMonths(1).atDay(1).atStartOfDay(BUSINESS_ZONE).toInstant();
        var items = new ArrayList<Entry>();

        var events = em.createQuery("""
                select e from AreaEvent e join fetch e.jurisdiction j join fetch j.area join fetch j.organization o
                where e.withdrawn = false and e.firstDay <= :last and e.lastDay >= :first
                  and j.validFrom <= :now and (j.validUntil is null or j.validUntil > :start)
                  and o.status = ACTIVE and o.type = ASSOCIATION
                """, AreaEvent.class).setParameter("last", selected.atEndOfMonth()).setParameter("first", first)
                .setParameter("now", now).setParameter("start", start).getResultList();
        for (var event : events) {
            var period = event.getJurisdiction();
            var finish = event.getLastDay().plusDays(1).atStartOfDay(BUSINESS_ZONE).toInstant();
            // A reassignment can shorten an already announced closed season.
            if (period.getValidUntil() != null && period.getValidUntil().isBefore(finish)) finish = period.getValidUntil();
            var begins = event.getStartsAt() == null ? event.getFirstDay().atStartOfDay(BUSINESS_ZONE).toInstant() : event.getStartsAt();
            if (!finish.isAfter(begins)) continue;
            items.add(new Entry(event.getId(), event.getKind().name(), event.getTitle(), event.getFirstDay(),
                    lastDay(finish), event.getStartsAt(), finish, event.getDetails(), period.getArea().getId(),
                    period.getArea().getName(), period.getOrganization().getName()));
        }

        // Reuse the effective end (including lifting and changes of jurisdiction) from the permit checks.
        var periods = em.createQuery("""
                select j from AreaJurisdiction j join fetch j.area join fetch j.organization o
                where o.status = ACTIVE and o.type = ASSOCIATION and j.validFrom < :end
                  and (j.validUntil is null or j.validUntil > :start)
                """, AreaJurisdiction.class).setParameter("end", end).setParameter("start", start).getResultList();
        var byArea = periods.stream().collect(Collectors.groupingBy(p -> p.getArea().getId()));
        for (var ban : bans.blocking(periods.stream().map(AreaJurisdiction::getArea).distinct().toList(), start, end)) {
            var effective = ban.from().isBefore(start) ? start : ban.from();
            var manager = byArea.get(ban.areaId())
                    .stream().filter(p -> p.includes(effective)).findFirst();
            if (manager.isEmpty()) continue;
            items.add(new Entry(ban.id(), "BAN", "Potpuna zabrana ribolova", LocalDate.ofInstant(ban.from(), BUSINESS_ZONE),
                    lastDay(ban.until()), ban.from(), ban.until(), ban.reason(), ban.areaId(), ban.areaName(),
                    manager.get().getOrganization().getName()));
        }
        items.sort(Comparator.comparing(Entry::firstDay).thenComparing(Entry::startsAt, Comparator.nullsFirst(Comparator.naturalOrder()))
                .thenComparing(Entry::area).thenComparing(Entry::title).thenComparing(Entry::id));
        return new Month(today, selected.toString(), List.copyOf(items));
    }

    private static LocalDate lastDay(Instant until) {
        return until == null ? null : LocalDate.ofInstant(until.minusNanos(1), BUSINESS_ZONE);
    }
}
