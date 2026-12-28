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
