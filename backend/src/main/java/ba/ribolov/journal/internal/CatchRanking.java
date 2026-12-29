package ba.ribolov.journal.internal;

import ba.ribolov.access.api.PortalAccounts;
import jakarta.persistence.EntityManager;
import java.math.BigDecimal;
import java.util.List;
import java.util.Locale;
import org.hibernate.Session;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Only the six safe columns in the signed-in projection are available to this query. */
@Service
@Transactional(readOnly = true)
public class CatchRanking {
    public enum Metric { WEIGHT, LENGTH }
    public record Result(long place, String angler, String species, String month,
                         BigDecimal weightKg, BigDecimal lengthCm, boolean own) {}
    public record Board(List<String> species, List<String> months, List<Result> items, long total,
                        int page, boolean hasNext) {}

    private static final int PAGE_SIZE = 25;
    private final PortalAccounts accounts;
    private final EntityManager em;

    CatchRanking(PortalAccounts accounts, EntityManager em) {
        this.accounts = accounts;
        this.em = em;
    }

    public Board list(PortalAccounts.Caller caller, Metric metric, String species, String month, int page) {
        accounts.requireSiteReader(caller);
        var fish = species == null ? "" : species.strip().replaceAll("\\s+", " ");
        var period = month == null ? "" : month.strip();
        if (metric == null || page < 0 || page > 100000 || fish.length() > 80
                || !period.isEmpty() && !period.matches("[0-9]{4}-(0[1-9]|1[0-2])"))
            throw new IllegalArgumentException("Provjerite vrstu ribe, mjesec i stranicu rang-liste.");

        var session = em.unwrap(Session.class);
        String name = CatchJournal.normalizedSpecies("species");
        var speciesOptions = session.createNativeQuery("select min(species) from journal.catch_ranking group by " + name, String.class)
                .getResultList().stream().sorted(String.CASE_INSENSITIVE_ORDER).toList();
        var months = session.createNativeQuery("select distinct catch_month from journal.catch_ranking order by catch_month desc", String.class)
                .getResultList();

        // Only trusted column names reach SQL. Rank before pagination and keep equal measures tied.
        String measure = metric == Metric.WEIGHT ? "weight_kg" : "length_cm";
        String filter = " where " + measure + " is not null" + (fish.isEmpty() ? "" : " and " + name + " = :fish")
                + (period.isEmpty() ? "" : " and catch_month = :period");
        var sql = """
                select rank() over (order by %s desc) as place_no, angler_name, species, catch_month,
                       weight_kg, length_cm, own, count(*) over ()
                from journal.catch_ranking
                %s
                order by place_no, catch_month desc, angler_name, species, weight_kg desc, length_cm desc, own desc
                """.formatted(measure, filter);
        var query = session.createNativeQuery(sql, Object[].class);
        if (!fish.isEmpty()) query.setParameter("fish", fish.toLowerCase(Locale.ROOT));
        if (!period.isEmpty()) query.setParameter("period", period);
        int offset = page * PAGE_SIZE;
        var rows = query.setFirstResult(offset).setMaxResults(PAGE_SIZE).getResultList();
        if (page > 0 && rows.isEmpty()) {
            // A withdrawal can remove the last page while a visitor is paging through results.
            page = 0;
            offset = 0;
            rows = query.setFirstResult(0).getResultList();
        }
        var results = rows.stream().map(row -> new Result(((Number) row[0]).longValue(), (String) row[1],
                (String) row[2], (String) row[3], (BigDecimal) row[4], (BigDecimal) row[5], (Boolean) row[6])).toList();
        long total = rows.isEmpty() ? 0 : ((Number) rows.getFirst()[7]).longValue();
        return new Board(speciesOptions, months, results, total, page, offset + results.size() < total);
    }
}
