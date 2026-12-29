package ba.ribolov.journal.internal;

import ba.ribolov.access.api.PortalAccounts;
import ba.ribolov.access.api.PortalAccounts.Caller;
import ba.ribolov.people.model.PersonAccount;
import jakarta.persistence.EntityManager;
import jakarta.persistence.EntityNotFoundException;
import jakarta.persistence.OptimisticLockException;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.*;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@Transactional(readOnly = true)
public class CatchJournal {
    static final ZoneId ZONE = ZoneId.of("Europe/Sarajevo");
    private static final int PAGE_SIZE = 12;
    public record Input(Long version, LocalDate caughtOn, String species, String spot, Double latitude, Double longitude,
                        BigDecimal weightKg, BigDecimal lengthCm, Boolean released, String note,
                        List<UUID> keepPhotos, List<String> newPhotos) {}
    public record Item(UUID id, long version, LocalDate caughtOn, String species, String spot, Double latitude, Double longitude,
                       BigDecimal weightKg, BigDecimal lengthCm, boolean released, String note, List<UUID> photos, boolean ranked) {}
    public record Participation(Long version, Boolean ranked) {}
    public record Stats(long count, long released, long speciesCount, BigDecimal totalKg,
                        BigDecimal heaviestKg, BigDecimal longestCm) {}
    public record Overview(LocalDate today, String participantName, List<Integer> years, Stats stats, List<Item> items, int page, boolean hasNext) {}

    private final EntityManager em;
    private final PortalAccounts accounts;
    private final Clock clock;

    CatchJournal(EntityManager em, PortalAccounts accounts, Clock clock) {
        this.em = em;
        this.accounts = accounts;
        this.clock = clock;
    }

    private PersonAccount owner(Caller caller, UUID context) {
        var role = accounts.requireAngler(caller, context);
        return em.createQuery("select a from PersonAccount a where a.user = :user and a.endedAt is null", PersonAccount.class)
                .setParameter("user", role.getUser()).getResultStream().findFirst()
                .orElseThrow(() -> new AccessDeniedException("Profil ribolovca nije povezan."));
    }

    // PostgreSQL's C locale only lowers ASCII. Keep diacritics, but count Šaran and šaran together.
    static String normalizedSpecies(String column) {
        String species = "lower(" + column + ")";
        for (String letter : List.of("Č", "Ć", "Đ", "Š", "Ž"))
            species = "replace(" + species + ", '" + letter + "', '" + letter.toLowerCase(Locale.ROOT) + "')";
        return species;
    }

    public Overview overview(Caller caller, UUID context, Integer year, int page) {
        var account = owner(caller, context);
        var today = LocalDate.now(clock.withZone(ZONE));
        if (page < 0 || page > 100000 || year != null && (year < 1 || year > today.getYear()))
            throw new IllegalArgumentException("Provjerite godinu i stranicu dnevnika.");
        var years = em.createQuery("select distinct year(e.caughtOn) from CatchEntry e where e.account = :owner order by 1 desc",
                        Integer.class).setParameter("owner", account).getResultList();
        String filter = " from CatchEntry e where e.account = :owner" + (year == null ? "" : " and year(e.caughtOn) = :year");
        String species = normalizedSpecies("e.species");
        var totals = em.createQuery("""
                select count(e), sum(case when e.released = true then 1 else 0 end), count(distinct %s),
                       sum(e.weightKg), max(e.weightKg), max(e.lengthCm)
                """.formatted(species) + filter, Object[].class).setParameter("owner", account);
        var entries = em.createQuery("select e" + filter + " order by e.caughtOn desc, e.createdAt desc, e.id", CatchEntry.class)
                .setParameter("owner", account).setFirstResult(page * PAGE_SIZE).setMaxResults(PAGE_SIZE + 1);
        if (year != null) {
            totals.setParameter("year", year);
            entries.setParameter("year", year);
        }
        var row = totals.getSingleResult();
        var stats = new Stats((Long) row[0], row[1] == null ? 0 : (Long) row[1], (Long) row[2],
                (BigDecimal) row[3], (BigDecimal) row[4], (BigDecimal) row[5]);
        var found = entries.getResultList();
        var results = found.stream().limit(PAGE_SIZE).toList();
        // One projection per page, without loading any binary content.
        var photos = new HashMap<UUID, List<UUID>>();
        if (!results.isEmpty()) {
            em.createQuery("select p.entry.id, p.id from CatchPhoto p where p.entry in :entries order by p.position", Object[].class)
                    .setParameter("entries", results).getResultList()
                    .forEach(r -> photos.computeIfAbsent((UUID) r[0], ignored -> new ArrayList<>()).add((UUID) r[1]));
        }
        return new Overview(today, account.getUser().getDisplayName(), years, stats,
                results.stream().map(e -> item(e, photos.getOrDefault(e.id, List.of()))).toList(), page, found.size() > PAGE_SIZE);
    }

    private Item item(CatchEntry e, List<UUID> photos) {
        return new Item(e.id, e.version, e.caughtOn, e.species, e.spot, e.latitude, e.longitude, e.weightKg,
                e.lengthCm, e.released, e.note, photos, e.ranked);
    }

    public byte[] photo(Caller caller, UUID context, UUID entryId, UUID photoId) {
        var account = owner(caller, context);
        return em.createQuery("""
                select p.content from CatchPhoto p where p.id = :photo and p.entry.id = :entry and p.entry.account = :owner
                """, byte[].class).setParameter("photo", photoId).setParameter("entry", entryId).setParameter("owner", account)
                .getResultStream().findFirst().orElseThrow(EntityNotFoundException::new);
    }

    private CatchEntry existing(PersonAccount owner, UUID id, Long version) {
        var entry = em.createQuery("select e from CatchEntry e where e.account = :owner and e.id = :id", CatchEntry.class)
                .setParameter("owner", owner).setParameter("id", id).getResultStream().findFirst()
                .orElseThrow(EntityNotFoundException::new);
        if (!entry.version.equals(version)) throw new OptimisticLockException();
        return entry;
    }

    @Transactional
    public Item save(Caller caller, UUID context, UUID id, Input input) {
        var account = owner(caller, context);
        if (input == null || (id == null) != (input.version() == null)) throw new IllegalArgumentException("Provjerite verziju ulova.");
        var now = clock.instant();
        var entry = id == null ? new CatchEntry(account, now) : existing(account, id, input.version());
        entry.edit(input, now);
        var keep = input.keepPhotos();
        var add = input.newPhotos();
        if (keep == null || add == null || keep.size() + add.size() > 3 || new HashSet<>(keep).size() != keep.size())
            throw new IllegalArgumentException("Uz jedan ulov možete sačuvati do tri fotografije.");
        var images = add.stream().map(JournalImage::clean).toList();
        if (id == null) em.persist(entry);
        // Check the row version before changing any attachment. A later failure rolls back the entire edit.
        em.flush();
        var positions = new TreeMap<Integer, UUID>();
        for (var photo : em.createQuery("select p.id, p.position from CatchPhoto p where p.entry = :entry", Object[].class)
                .setParameter("entry", entry).getResultList()) {
            UUID photoId = (UUID) photo[0];
            if (keep.contains(photoId)) positions.put((Integer) photo[1], photoId);
            else em.createQuery("delete from CatchPhoto p where p.id = :id and p.entry = :entry")
                    .setParameter("id", photoId).setParameter("entry", entry).executeUpdate();
        }
        if (positions.size() != keep.size()) throw new IllegalArgumentException("Fotografija ne pripada ovom ulovu.");
        for (var image : images) {
            int position = 1;
            while (positions.containsKey(position)) position++;
            var photo = new CatchPhoto(entry, position, image);
            em.persist(photo);
            positions.put(position, photo.id);
        }
        return item(entry, List.copyOf(positions.values()));
    }

    @Transactional
    public Participation participate(Caller caller, UUID context, UUID id, Participation request) {
        var account = owner(caller, context);
        if (request == null || request.version() == null || request.ranked() == null)
            throw new IllegalArgumentException("Navedite verziju ulova i izbor za rang-listu.");
        var entry = existing(account, id, request.version());
        entry.participate(request.ranked());
        em.flush();
        return new Participation(entry.version, entry.ranked);
    }

    @Transactional
    public void delete(Caller caller, UUID context, UUID id, long version) {
        var entry = existing(owner(caller, context), id, version);
        em.createQuery("delete from CatchPhoto p where p.entry = :entry").setParameter("entry", entry).executeUpdate();
        em.remove(entry);
        em.flush();
    }
}
