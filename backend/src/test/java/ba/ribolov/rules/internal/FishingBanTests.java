package ba.ribolov.rules.internal;

import ba.ribolov.access.api.OperationalAccess;
import ba.ribolov.access.api.Role;
import ba.ribolov.access.model.ApplicationUser;
import ba.ribolov.access.model.RoleAssignment;
import ba.ribolov.organizations.model.Organization;
import ba.ribolov.organizations.model.OrganizationType;
import ba.ribolov.rules.api.FishingBans;
import ba.ribolov.rules.internal.application.FishingBanRegister;
import ba.ribolov.rules.internal.application.FishingBanRegister.BanState;
import ba.ribolov.rules.internal.application.FishingBanRegister.BanView;
import ba.ribolov.rules.internal.application.FishingBanRegister.Lift;
import ba.ribolov.rules.internal.application.FishingBanRegister.Publish;
import ba.ribolov.waters.model.AreaJurisdiction;
import ba.ribolov.waters.model.FishingArea;
import jakarta.persistence.EntityManager;
import jakarta.persistence.EntityNotFoundException;
import jakarta.persistence.OptimisticLockException;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import org.springframework.transaction.annotation.Transactional;
import static org.assertj.core.api.Assertions.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest
@ActiveProfiles("test")
@AutoConfigureMockMvc
@Transactional
class FishingBanTests {
    private static final String ISSUER = "https://identity.example.test";
    private static final ZoneId ZONE = ZoneId.of("Europe/Sarajevo");
    private static final LocalDate TODAY = LocalDate.now(ZONE);
    @Autowired EntityManager em;
    @Autowired FishingBanRegister register;
    @Autowired FishingBans bans;
    @Autowired MockMvc mvc;

    @Test
    void administratorPublishesAndLiftsBansAndOperatorsReadThem() {
        var a = organization("Udruženje A");
        var b = organization("Udruženje B");
        var admin = context(Role.ASSOCIATION_ADMIN, a, "admin-a");
        var operator = context(Role.OPERATOR, a, "operator-a");
        var vrbas = area("Vrbas", a, TODAY.minusYears(1), null);
        // The association stops managing Pliva in 20 days.
        var pliva = area("Pliva", a, TODAY.minusYears(1), TODAY.plusDays(20));
        var sana = area("Sana", b, TODAY.minusYears(1), null);

        assertThat(register.areas(caller("admin-a"), admin.getId())).extracting(FishingBanRegister.BanArea::name).containsExactly("Pliva", "Vrbas");
        assertThatThrownBy(() -> register.areas(caller("operator-a"), operator.getId())).isInstanceOf(AccessDeniedException.class);
        assertThatThrownBy(() -> register.publish(caller("operator-a"), operator.getId(), new Publish(vrbas.getId(), null, null, "Mrijest")))
                .isInstanceOf(AccessDeniedException.class);
        for (var invalid : List.of(new Publish(null, null, null, "Mrijest"),
                new Publish(vrbas.getId(), TODAY.minusDays(1), null, "Mrijest"),
                new Publish(vrbas.getId(), TODAY.plusDays(5), TODAY.plusDays(4), "Mrijest"),
                new Publish(vrbas.getId(), null, TODAY.minusDays(1), "Mrijest"),
                new Publish(vrbas.getId(), null, null, " "),
                new Publish(vrbas.getId(), null, null, "x".repeat(1001))))
            assertThatThrownBy(() -> register.publish(caller("admin-a"), admin.getId(), invalid)).as(String.valueOf(invalid))
                    .isInstanceOf(IllegalArgumentException.class);
        // An area of another association, or an unknown one, is not available.
        assertThatThrownBy(() -> register.publish(caller("admin-a"), admin.getId(), new Publish(sana.getId(), null, null, "Mrijest")))
                .isInstanceOf(EntityNotFoundException.class);
        assertThatThrownBy(() -> register.publish(caller("admin-a"), admin.getId(), new Publish(UUID.randomUUID(), null, null, "Mrijest")))
                .isInstanceOf(EntityNotFoundException.class);
        // A ban cannot start after the association stops managing the area.
        assertThatThrownBy(() -> register.publish(caller("admin-a"), admin.getId(), new Publish(pliva.getId(), TODAY.plusDays(25), null, "Mrijest")))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("Pliva");

        // From now on, until further notice.
        Instant before = Instant.now();
        var pollution = register.publish(caller("admin-a"), admin.getId(), new Publish(vrbas.getId(), TODAY, null, "  Izlivanje otpadnih voda  "));
        assertThat(pollution.state()).isEqualTo(BanState.ACTIVE);
        assertThat(pollution.startsAt()).isBetween(before.minusSeconds(1), Instant.now());
        assertThat(pollution.endsAt()).isNull();
        assertThat(pollution.effectiveUntil()).isNull();
        assertThat(pollution.reason()).isEqualTo("Izlivanje otpadnih voda");
        assertThat(pollution.createdBy()).isEqualTo("admin-a");
        // Scheduled whole days: the last day is included.
        var spawning = register.publish(caller("admin-a"), admin.getId(), new Publish(vrbas.getId(), TODAY.plusDays(10), TODAY.plusDays(12), "Mrijest"));
        assertThat(spawning.state()).isEqualTo(BanState.SCHEDULED);
        assertThat(spawning.startsAt()).isEqualTo(midnight(TODAY.plusDays(10)));
        assertThat(spawning.endsAt()).isEqualTo(midnight(TODAY.plusDays(13)));
        assertThat(spawning.effectiveUntil()).isEqualTo(midnight(TODAY.plusDays(13)));
        // Until further notice, but the association manages Pliva only for 20 more days.
        var drought = register.publish(caller("admin-a"), admin.getId(), new Publish(pliva.getId(), null, null, "Niski vodostaj"));
        assertThat(drought.state()).isEqualTo(BanState.ACTIVE);
        assertThat(drought.endsAt()).isNull();
        assertThat(drought.effectiveUntil()).isEqualTo(midnight(TODAY.plusDays(20)));
        assertThat(drought.endsWithJurisdiction()).isTrue();
        assertThat(pollution.endsWithJurisdiction()).isFalse();

        // Operators read the bans: those in effect first, then the scheduled ones.
        assertThat(register.list(caller("operator-a"), operator.getId())).extracting(BanView::state)
                .containsExactly(BanState.ACTIVE, BanState.ACTIVE, BanState.SCHEDULED);

        // Lifting needs the administrator, the current version and a reason; it happens once.
        assertThatThrownBy(() -> register.lift(caller("operator-a"), operator.getId(), pollution.id(), new Lift(pollution.version(), "Sanirano")))
                .isInstanceOf(AccessDeniedException.class);
        assertThatThrownBy(() -> register.lift(caller("admin-a"), admin.getId(), pollution.id(), new Lift(pollution.version() + 1, "Sanirano")))
                .isInstanceOf(OptimisticLockException.class);
        assertThatThrownBy(() -> register.lift(caller("admin-a"), admin.getId(), pollution.id(), new Lift(pollution.version(), " ")))
                .isInstanceOf(IllegalArgumentException.class);
        var lifted = register.lift(caller("admin-a"), admin.getId(), pollution.id(), new Lift(pollution.version(), " Sanirano "));
        assertThat(lifted.state()).isEqualTo(BanState.LIFTED);
        assertThat(lifted.liftedBy()).isEqualTo("admin-a");
        assertThat(lifted.liftReason()).isEqualTo("Sanirano");
        assertThat(lifted.effectiveUntil()).isEqualTo(lifted.liftedAt());
        assertThat(lifted.endsAt()).isNull();
        assertThatThrownBy(() -> register.lift(caller("admin-a"), admin.getId(), pollution.id(), new Lift(lifted.version(), "Opet")))
                .isInstanceOf(IllegalStateException.class);
        // A scheduled ban that is lifted never applies.
        var withdrawn = register.lift(caller("admin-a"), admin.getId(), spawning.id(), new Lift(spawning.version(), "Pogrešan datum"));
        assertThat(withdrawn.state()).isEqualTo(BanState.WITHDRAWN);
        assertThat(withdrawn.effectiveUntil()).isEqualTo(withdrawn.startsAt());
        // Bans that no longer apply follow, from the latest start.
        assertThat(register.list(caller("admin-a"), admin.getId())).extracting(BanView::state)
                .containsExactly(BanState.ACTIVE, BanState.WITHDRAWN, BanState.LIFTED);
    }

    @Test
    void bansBlockSalesOnlyWhileTheAssociationManagesTheArea() {
        var a = organization("Udruženje A");
        var b = organization("Udruženje B");
        var adminA = context(Role.ASSOCIATION_ADMIN, a, "admin-a");
        var adminB = context(Role.ASSOCIATION_ADMIN, b, "admin-b");
        // A manages the Vrbas for 30 more days, then B takes over.
        var vrbas = area("Vrbas", a, TODAY.minusYears(1), TODAY.plusDays(30));
        jurisdiction(vrbas, b, TODAY.plusDays(30), null);
        var pliva = area("Pliva", a, TODAY.minusYears(1), null);

        var open = register.publish(caller("admin-a"), adminA.getId(), new Publish(vrbas.getId(), null, null, "Zagađenje"));
        assertThat(open.effectiveUntil()).isEqualTo(midnight(TODAY.plusDays(30)));
        // B publishes for the time it manages the area, not before.
        assertThatThrownBy(() -> register.publish(caller("admin-b"), adminB.getId(), new Publish(vrbas.getId(), TODAY.plusDays(29), null, "Mrijest")))
                .isInstanceOf(IllegalStateException.class);
        var later = register.publish(caller("admin-b"), adminB.getId(), new Publish(vrbas.getId(), TODAY.plusDays(40), TODAY.plusDays(41), "Mrijest"));
        assertThat(later.state()).isEqualTo(BanState.SCHEDULED);

        assertThat(bans.blocking(List.of(vrbas), midnight(TODAY.plusDays(29)), midnight(TODAY.plusDays(31))))
                .singleElement().satisfies(blocking -> {
                    assertThat(blocking.id()).isEqualTo(open.id());
                    assertThat(blocking.areaName()).isEqualTo("Vrbas");
                    assertThat(blocking.until()).isEqualTo(midnight(TODAY.plusDays(30)));
                    assertThat(blocking.reason()).isEqualTo("Zagađenje");
                });
        // After A's jurisdiction ends its ban no longer applies; B's ban applies in its own period.
        assertThat(bans.blocking(List.of(vrbas), midnight(TODAY.plusDays(31)), midnight(TODAY.plusDays(40)))).isEmpty();
        assertThat(bans.blocking(List.of(vrbas), midnight(TODAY.plusDays(35)), null)).extracting(FishingBans.Blocking::id).containsExactly(later.id());
        assertThat(bans.blocking(List.of(vrbas, pliva), midnight(TODAY.plusDays(41)), midnight(TODAY.plusDays(42))))
                .extracting(FishingBans.Blocking::id).containsExactly(later.id());
        assertThat(bans.blocking(List.of(vrbas, pliva), midnight(TODAY.plusDays(42)), midnight(TODAY.plusDays(43)))).isEmpty();

        // A withdrawn ban never blocks; a lifted one blocks only until it was lifted.
        var scheduled = register.publish(caller("admin-a"), adminA.getId(), new Publish(pliva.getId(), TODAY.plusDays(5), TODAY.plusDays(6), "Mrijest"));
        register.lift(caller("admin-a"), adminA.getId(), scheduled.id(), new Lift(scheduled.version(), "Pogrešan datum"));
        var current = register.publish(caller("admin-a"), adminA.getId(), new Publish(pliva.getId(), null, null, "Zagađenje"));
        Instant whilePublished = Instant.now();
        assertThat(bans.blocking(List.of(pliva), midnight(TODAY.plusDays(5)), midnight(TODAY.plusDays(6))))
                .extracting(FishingBans.Blocking::id).containsExactly(current.id());
        var lifted = register.lift(caller("admin-a"), adminA.getId(), current.id(), new Lift(current.version(), "Sanirano"));
        assertThat(bans.blocking(List.of(pliva), lifted.liftedAt(), null)).isEmpty();
        assertThat(bans.blocking(List.of(pliva), whilePublished, null)).extracting(FishingBans.Blocking::until).containsExactly(lifted.liftedAt());
        assertThat(bans.blocking(List.of(), whilePublished, null)).isEmpty();
    }

    @Test
    void anotherAssociationNeitherSeesNorLiftsBans() {
        var a = organization("Udruženje A");
        var b = organization("Udruženje B");
        var adminA = context(Role.ASSOCIATION_ADMIN, a, "admin-a");
        var adminB = context(Role.ASSOCIATION_ADMIN, b, "admin-b");
        var vrbas = area("Vrbas", a, TODAY.minusYears(1), null);
        var ban = register.publish(caller("admin-a"), adminA.getId(), new Publish(vrbas.getId(), null, null, "Zagađenje"));

        assertThat(register.list(caller("admin-b"), adminB.getId())).isEmpty();
        assertThat(register.areas(caller("admin-b"), adminB.getId())).isEmpty();
        assertThatThrownBy(() -> register.lift(caller("admin-b"), adminB.getId(), ban.id(), new Lift(ban.version(), "Tuđa")))
                .isInstanceOf(EntityNotFoundException.class);
        assertThatThrownBy(() -> register.publish(caller("admin-b"), adminB.getId(), new Publish(vrbas.getId(), null, null, "Tuđa")))
                .isInstanceOf(EntityNotFoundException.class);
        // A caller without the selected role gets nothing.
        assertThatThrownBy(() -> register.list(caller("admin-b"), adminA.getId())).isInstanceOf(AccessDeniedException.class);
    }

    @Test
    void httpRoutesUseTheSelectedRoleAndCsrf() throws Exception {
        var a = organization("Udruženje A");
        var admin = context(Role.ASSOCIATION_ADMIN, a, "admin-a");
        var operator = context(Role.OPERATOR, a, "operator-a");
        var vrbas = area("Vrbas", a, TODAY.minusYears(1), null);
        String body = "{\"areaId\":\"" + vrbas.getId() + "\",\"firstDay\":\"" + TODAY.plusDays(3) + "\",\"lastDay\":\"" + TODAY.plusDays(5)
                + "\",\"reason\":\"Mrijest\"}";

        mvc.perform(post("/api/v1/fishing-bans").header("X-Access-Context", admin.getId()).with(login("admin-a"))
                .contentType("application/json").content(body)).andExpect(status().isForbidden());
        mvc.perform(post("/api/v1/fishing-bans").header("X-Access-Context", operator.getId()).with(csrf()).with(login("operator-a"))
                .contentType("application/json").content(body)).andExpect(status().isForbidden());
        mvc.perform(post("/api/v1/fishing-bans").header("X-Access-Context", admin.getId()).with(csrf()).with(login("admin-a"))
                .contentType("application/json").content(body.replace(TODAY.plusDays(3).toString(), "3.12.2026."))).andExpect(status().isBadRequest());
        var created = mvc.perform(post("/api/v1/fishing-bans").header("X-Access-Context", admin.getId()).with(csrf()).with(login("admin-a"))
                        .contentType("application/json").content(body))
                .andExpect(status().isCreated()).andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.state").value("SCHEDULED")).andExpect(jsonPath("$.area.name").value("Vrbas"))
                .andExpect(jsonPath("$.endsAt").value(midnight(TODAY.plusDays(6)).toString())).andReturn();
        String id = read(created, "$.id");
        mvc.perform(get("/api/v1/fishing-bans").header("X-Access-Context", operator.getId()).with(login("operator-a")))
                .andExpect(status().isOk()).andExpect(jsonPath("$[0].reason").value("Mrijest")).andExpect(jsonPath("$[0].createdBy").value("admin-a"));
        mvc.perform(get("/api/v1/fishing-bans/areas").header("X-Access-Context", admin.getId()).with(login("admin-a")))
                .andExpect(status().isOk()).andExpect(jsonPath("$[0].name").value("Vrbas")).andExpect(jsonPath("$[0].jurisdictions[0].validUntil").isEmpty());
        mvc.perform(post("/api/v1/fishing-bans/" + id + "/lifting").header("X-Access-Context", admin.getId()).with(csrf()).with(login("admin-a"))
                .contentType("application/json").content("{\"version\":4,\"reason\":\"Pogrešan datum\"}")).andExpect(status().isConflict());
        mvc.perform(post("/api/v1/fishing-bans/" + id + "/lifting").header("X-Access-Context", admin.getId()).with(csrf()).with(login("admin-a"))
                        .contentType("application/json").content("{\"version\":0,\"reason\":\"Pogrešan datum\"}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.state").value("WITHDRAWN")).andExpect(jsonPath("$.liftedBy").value("admin-a"));
        mvc.perform(post("/api/v1/fishing-bans/" + UUID.randomUUID() + "/lifting").header("X-Access-Context", admin.getId()).with(csrf())
                .with(login("admin-a")).contentType("application/json").content("{\"version\":0,\"reason\":\"X\"}")).andExpect(status().isNotFound());
        mvc.perform(get("/api/v1/fishing-bans").with(login("admin-a"))).andExpect(status().isBadRequest());
    }

    private static Instant midnight(LocalDate day) { return day.atStartOfDay(ZONE).toInstant(); }
    private FishingArea area(String name, Organization organization, LocalDate from, LocalDate until) {
        var area = new FishingArea(name);
        em.persist(area);
        jurisdiction(area, organization, from, until);
        return area;
    }
    private void jurisdiction(FishingArea area, Organization organization, LocalDate from, LocalDate until) {
        em.persist(new AreaJurisdiction(area, organization, midnight(from), until == null ? null : midnight(until), "Rješenje 1/2026"));
        em.flush();
    }
    private String read(MvcResult result, String path) throws Exception {
        return com.jayway.jsonpath.JsonPath.read(result.getResponse().getContentAsString(StandardCharsets.UTF_8), path);
    }
    private RequestPostProcessor login(String subject) { return oidcLogin().idToken(t -> t.subject(subject).claim("iss", ISSUER)); }
    private OperationalAccess.Caller caller(String subject) { return new OperationalAccess.Caller(ISSUER, subject); }
    private Organization organization(String name) { var o = new Organization(name, OrganizationType.ASSOCIATION, null, null); em.persist(o); return o; }
    private RoleAssignment context(Role role, Organization organization, String subject) {
        var user = new ApplicationUser(ISSUER, subject);
        user.updateProfile(subject, true);
        em.persist(user);
        var grant = new RoleAssignment(user, role, organization, Instant.now().minusSeconds(60), null);
        em.persist(grant); em.flush(); return grant;
    }
}
