package ba.ribolov.journal.internal;

import ba.ribolov.access.api.PortalAccounts.Caller;
import ba.ribolov.access.internal.application.AccessContextService;
import ba.ribolov.people.internal.application.SelfRegistration;
import jakarta.persistence.EntityManager;
import jakarta.persistence.EntityNotFoundException;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.*;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;
import static org.assertj.core.api.Assertions.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Transactional
class CatchJournalTests {
    static final String ISSUER = "https://identity.example.test";
    static final String URL = "/api/v1/portal/catches";
    static final String CONTEXT = "X-Access-Context";
    private final Caller owner = new Caller(ISSUER, "marko", "marko@example.test", true, "Marko");
    private final Caller other = new Caller(ISSUER, "ana", "ana@example.test", true, "Ana");
    private final LocalDate day = LocalDate.of(2024, 7, 3);
    @Autowired SelfRegistration registration;
    @Autowired AccessContextService contexts;
    @Autowired EntityManager em;
    @Autowired MockMvc mvc;
    @Autowired CatchJournal journal;
    @Autowired CatchRanking ranking;
    private UUID role, otherRole;

    @BeforeEach
    void prepare() {
        role = angler(owner);
        otherRole = angler(other);
    }

    private UUID angler(Caller person) {
        registration.open(person, new SelfRegistration.Open(person.displayName(), "Test", LocalDate.of(1990, 1, 1), "BA", null));
        return contexts.available(ISSUER, person.subject()).get(0).id();
    }

    private CatchJournal.Input input(LocalDate date, String species, String kg) {
        return new CatchJournal.Input(null, date, species, "Ispod mosta", null, null,
                kg == null ? null : new BigDecimal(kg), null, true, null, List.of(), List.of());
    }

    public static String jpeg() throws Exception {
        var output = new ByteArrayOutputStream();
        ImageIO.write(new BufferedImage(3, 4, BufferedImage.TYPE_INT_RGB), "jpeg", output);
        return Base64.getEncoder().encodeToString(output.toByteArray());
    }

    private static final String BOARD = "/api/v1/site/catch-ranking";

    // H2 creates the entity schema without Flyway. This read projection substitutes for V041 in the query tests.
    // The real view, account lifetime, owner flag and row policies are checked with the PostgreSQL runtime role.
    private static final String TEST_BOARD = """
            create or replace view journal.catch_ranking as
            select u.display_name as angler_name, e.species, formatdatetime(e.caught_on,'yyyy-MM') as catch_month,
                   e.weight_kg, e.length_cm, false as own
            from journal.catch_entry e join people.person_account a on e.account_id = a.id
            join access.application_user u on u.id = a.user_id
            where e.ranked and u.active and a.ended_at is null;
            """;

    @Test
    @org.springframework.test.context.jdbc.Sql(statements = TEST_BOARD)
    void rankingIsOptInAndNeverReturnsPrivateFields() throws Exception {
        var login = oidcLogin().idToken(t -> t.subject("marko").claim("iss", ISSUER));
        var ana = oidcLogin().idToken(t -> t.subject("ana").claim("iss", ISSUER));
        var item = journal.save(owner, role, null, input(day, "Šaran", "2.5"));
        var unmeasured = journal.save(owner, role, null, input(day, "Som", null));
        var path = URL + "/" + item.id() + "/ranking";
        String join = "{\"version\":0,\"ranked\":true}";
        assertThat(item.ranked()).isFalse();
        mvc.perform(get(BOARD)).andExpect(status().isUnauthorized());
        mvc.perform(get(BOARD).with(ana)).andExpect(status().isOk()).andExpect(jsonPath("$.items").isEmpty());
        mvc.perform(get(BOARD).with(ana).param("month", "2024-13")).andExpect(status().isBadRequest());
        mvc.perform(put(path).with(login).header(CONTEXT, role).contentType("application/json").content(join))
                .andExpect(status().isForbidden());
        mvc.perform(put(path).with(ana).with(csrf()).header(CONTEXT, otherRole).contentType("application/json").content(join))
                .andExpect(status().isNotFound());
        mvc.perform(put(URL + "/" + unmeasured.id() + "/ranking").with(login).with(csrf()).header(CONTEXT, role)
                .contentType("application/json").content(join)).andExpect(status().isBadRequest());
        mvc.perform(put(path).with(login).with(csrf()).header(CONTEXT, role).contentType("application/json").content(join))
                .andExpect(status().isOk()).andExpect(jsonPath("$.version").value(1)).andExpect(jsonPath("$.ranked").value(true));
        mvc.perform(get(BOARD).with(ana).param("species", "šaran").param("month", "2024-07"))
                .andExpect(status().isOk()).andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.items[0].weightKg").value(2.5)).andExpect(jsonPath("$.items[0].month").value("2024-07"))
                .andExpect(jsonPath("$.items[0].id").doesNotExist()).andExpect(jsonPath("$.items[0].spot").doesNotExist())
                .andExpect(jsonPath("$.items[0].caughtOn").doesNotExist()).andExpect(jsonPath("$.items[0].photos").doesNotExist())
                .andExpect(jsonPath("$.items[0].note").doesNotExist()).andExpect(jsonPath("$.items[0].latitude").doesNotExist())
                .andExpect(jsonPath("$.items[0].longitude").doesNotExist()).andExpect(jsonPath("$.species.length()").value(1));
        mvc.perform(put(path).with(login).with(csrf()).header(CONTEXT, role).contentType("application/json").content(join))
                .andExpect(status().isConflict());
        mvc.perform(put(path).with(login).with(csrf()).header(CONTEXT, role).contentType("application/json")
                .content("{\"version\":1,\"ranked\":false}")).andExpect(status().isOk()).andExpect(jsonPath("$.ranked").value(false));
        assertThat(ranking.list(other, CatchRanking.Metric.WEIGHT, null, null, 0).items()).isEmpty();
        assertThat(journal.overview(owner, role, null, 0).items()).hasSize(2);
    }

    @Test
    @org.springframework.test.context.jdbc.Sql(statements = TEST_BOARD)
    void orderUsesTheSelectedMeasurementAcrossPagesAndTiesShareTheirRank() {
        for (int i = 0; i < 27; i++) {
            var fish = journal.save(owner, role, null, new CatchJournal.Input(null, day, i % 2 == 0 ? "Šaran" : "šaran",
                    "Obala", null, null, BigDecimal.valueOf(i < 2 ? 30 : 28 - i), BigDecimal.valueOf(i + 1),
                    true, null, List.of(), List.of()));
            journal.participate(owner, role, fish.id(), new CatchJournal.Participation(0L, true));
        }
        var weight = ranking.list(other, CatchRanking.Metric.WEIGHT, "ŠARAN", "2024-07", 0);
        assertThat(weight.species()).hasSize(1);
        assertThat(weight.total()).isEqualTo(27);
        assertThat(weight.hasNext()).isTrue();
        assertThat(weight.items()).hasSize(25).extracting(CatchRanking.Result::place).startsWith(1L, 1L, 3L);
        var next = ranking.list(other, CatchRanking.Metric.WEIGHT, null, null, 1);
        assertThat(next.items()).extracting(CatchRanking.Result::place).containsExactly(26L, 27L);
        assertThat(next.hasNext()).isFalse();
        assertThat(ranking.list(other, CatchRanking.Metric.LENGTH, null, null, 0).items().getFirst().lengthCm())
                .isEqualByComparingTo("27");
        assertThat(ranking.list(other, CatchRanking.Metric.WEIGHT, null, "2024-06", 0).items()).isEmpty();
        assertThat(ranking.list(other, CatchRanking.Metric.WEIGHT, "Som", null, 0).items()).isEmpty();
    }

    @Test
    void statisticsCoverAllPagesOfOneJournalAndDistinguishUnknownMeasurements() {
        journal.save(owner, role, null, input(day.minusYears(1), "Smuđ", null));
        for (int i = 0; i < 13; i++)
            journal.save(owner, role, null, input(day.plusDays(i), i == 0 ? "  Šaran " : "šaran", "1.025"));
        journal.save(other, otherRole, null, input(day, "Som", "10"));
        em.flush();
        em.clear();
        var page = journal.overview(owner, role, 2024, 0);
        assertThat(page.years()).containsExactly(2024, 2023);
        assertThat(page.hasNext()).isTrue();
        assertThat(page.items()).hasSize(12);
        assertThat(page.stats().count()).isEqualTo(13);
        assertThat(page.stats().released()).isEqualTo(13);
        assertThat(page.stats().speciesCount()).isOne();
        assertThat(page.stats().totalKg()).isEqualByComparingTo("13.325");
        assertThat(page.stats().heaviestKg()).isEqualByComparingTo("1.025");
        assertThat(page.stats().longestCm()).isNull();
        assertThat(journal.overview(owner, role, 2024, 1).items()).singleElement()
                .satisfies(item -> assertThat(item.species()).isEqualTo("Šaran"));
        assertThat(journal.overview(owner, role, 2023, 0).stats().totalKg()).isNull();
        assertThat(journal.overview(owner, role, null, 0).stats().count()).isEqualTo(14);
    }

    @Test
    void photosAndChangesRequireTheOwnerContextCsrfAndCurrentVersion() throws Exception {
        var login = oidcLogin().idToken(t -> t.subject("marko").claim("iss", ISSUER));
        var ana = oidcLogin().idToken(t -> t.subject("ana").claim("iss", ISSUER));
        String body = """
                {"caughtOn":"2024-07-03","species":"Klen","spot":"Vrbas, lijeva obala","latitude":44.71,"longitude":17.24,
                 "lengthCm":33.5,"released":false,"keepPhotos":[],"newPhotos":["%s","%s"]}
                """.formatted(jpeg(), jpeg());
        mvc.perform(get(URL)).andExpect(status().isUnauthorized());
        mvc.perform(get(URL).with(login).header(CONTEXT, otherRole)).andExpect(status().isForbidden());
        mvc.perform(post(URL).with(login).header(CONTEXT, role).contentType("application/json").content(body))
                .andExpect(status().isForbidden());
        mvc.perform(post(URL).with(login).with(csrf()).header(CONTEXT, role).contentType("application/json").content(body))
                .andExpect(status().isCreated()).andExpect(jsonPath("$.photos.length()").value(2));
        em.flush();
        em.clear();
        mvc.perform(get(URL).with(login).header(CONTEXT, role)).andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "no-store")).andExpect(jsonPath("$.stats.longestCm").value(33.5))
                .andExpect(jsonPath("$.items[0].account").doesNotExist()).andExpect(jsonPath("$.items[0].newPhotos").doesNotExist());
        var item = journal.overview(owner, role, null, 0).items().getFirst();
        String path = URL + "/" + item.id();
        String photo = path + "/photos/" + item.photos().getFirst();
        mvc.perform(get(photo).with(login).header(CONTEXT, role)).andExpect(status().isOk())
                .andExpect(content().contentType("image/jpeg")).andExpect(header().string("Cache-Control", "no-store"));
        mvc.perform(get(photo).with(ana).header(CONTEXT, otherRole)).andExpect(status().isNotFound());
        mvc.perform(delete(path + "?version=0").with(ana).with(csrf()).header(CONTEXT, otherRole)).andExpect(status().isNotFound());
        String edit = """
                {"version":0,"caughtOn":"2024-07-03","species":"Klen","spot":"Vrbas, lijeva obala","latitude":44.71,
                 "longitude":17.24,"lengthCm":33.5,"released":false,"keepPhotos":["%s"],"newPhotos":[]}
                """.formatted(item.photos().getLast());
        mvc.perform(put(path).with(login).with(csrf()).header(CONTEXT, role).contentType("application/json").content(edit))
                .andExpect(status().isOk()).andExpect(jsonPath("$.version").value(1)).andExpect(jsonPath("$.photos.length()").value(1));
        mvc.perform(get(photo).with(login).header(CONTEXT, role)).andExpect(status().isNotFound());
        mvc.perform(put(path).with(login).with(csrf()).header(CONTEXT, role).contentType("application/json").content(edit))
                .andExpect(status().isConflict());
        mvc.perform(delete(path + "?version=0").with(login).with(csrf()).header(CONTEXT, role)).andExpect(status().isConflict());
        mvc.perform(delete(path + "?version=1").with(login).with(csrf()).header(CONTEXT, role)).andExpect(status().isOk());
        assertThat(journal.overview(owner, role, null, 0).items()).isEmpty();
        assertThat(em.createQuery("select count(p) from CatchPhoto p", Long.class).getSingleResult()).isZero();
    }

    @Test
    void invalidMeasurementsDatesAndImagesAreRejected() {
        var bad = List.of(input(day, " ", "5"), input(day, "Som", "0"), input(day, "Som", "0.0001"),
                input(LocalDate.now().plusDays(2), "Som", null),
                new CatchJournal.Input(null, day, "Som", "Most", 10d, null, null, null, false, null, List.of(), List.of()),
                new CatchJournal.Input(null, day, "Som", "Most", null, null, null, null, true, null, List.of(), List.of("bm90YWpwZw==")),
                new CatchJournal.Input(null, day, "Som", "Most", null, null, null, null, true, null, List.of(), List.of("1","2","3","4")));
        for (var item : bad)
            assertThatThrownBy(() -> journal.save(owner, role, null, item)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> journal.photo(other, otherRole, UUID.randomUUID(), UUID.randomUUID()))
                .isInstanceOf(EntityNotFoundException.class);
    }
}
