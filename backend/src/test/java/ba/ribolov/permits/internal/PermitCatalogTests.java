package ba.ribolov.permits.internal;

import ba.ribolov.access.api.OperationalAccess;
import ba.ribolov.access.api.Role;
import ba.ribolov.access.model.ApplicationUser;
import ba.ribolov.access.model.RoleAssignment;
import ba.ribolov.organizations.model.Organization;
import ba.ribolov.organizations.model.OrganizationType;
import ba.ribolov.permits.internal.application.PermitCatalog;
import ba.ribolov.permits.internal.application.PermitCatalog.Confirm;
import ba.ribolov.permits.internal.application.PermitCatalog.Draft;
import ba.ribolov.permits.internal.application.PermitCatalog.ProductState;
import ba.ribolov.permits.internal.application.PermitCatalog.ProductView;
import ba.ribolov.permits.internal.application.PermitCatalog.VersionState;
import ba.ribolov.permits.internal.application.PermitCatalog.VersionView;
import ba.ribolov.permits.internal.domain.ProductVersion;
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
import static ba.ribolov.permits.internal.domain.ProductVersion.Duration.*;
import static ba.ribolov.permits.internal.domain.ProductVersion.Purpose.*;
import static org.assertj.core.api.Assertions.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest
@ActiveProfiles("test")
@AutoConfigureMockMvc
@Transactional
class PermitCatalogTests {
    private static final String ISSUER = "https://identity.example.test";
    private static final ZoneId ZONE = ZoneId.of("Europe/Sarajevo");
    private static final LocalDate TODAY = LocalDate.now(ZONE);
    @Autowired EntityManager em;
    @Autowired PermitCatalog catalog;
    @Autowired MockMvc mvc;

    @Test
    void administratorPublishesVersionsAndOperatorsSeeOnlyWhatIsPublished() {
        var a = organization("Udruženje A");
        var b = organization("Udruženje B");
        var admin = context(Role.ASSOCIATION_ADMIN, a, "admin-a");
        var operator = context(Role.OPERATOR, a, "operator-a");
        var upper = area("Vrbas – gornji tok", a, TODAY.minusYears(1), null);
        // The jurisdiction over the lower course ends in 100 days.
        var lower = area("Vrbas – donji tok", a, TODAY.minusYears(1), TODAY.plusDays(100));
        var foreign = area("Sana", b, TODAY.minusYears(1), null);

        // The administrator chooses among the areas the association manages; operators do not edit the catalog.
        assertThat(catalog.areas(caller("admin-a"), admin.getId())).extracting(PermitCatalog.CoverageArea::name)
                .containsExactly("Vrbas – donji tok", "Vrbas – gornji tok");
        assertThatThrownBy(() -> catalog.areas(caller("operator-a"), operator.getId())).isInstanceOf(AccessDeniedException.class);
        assertThatThrownBy(() -> catalog.create(caller("operator-a"), operator.getId(), weekly(TODAY, null, upper)))
                .isInstanceOf(AccessDeniedException.class);
        assertThatThrownBy(() -> catalog.create(caller("admin-a"), admin.getId(), weekly(TODAY, null, foreign)))
                .isInstanceOf(EntityNotFoundException.class);

        for (var invalid : List.of(
                new Draft(null, " ", STANDARD, false, "15", null, DAY, null, TODAY, null, null, List.of(upper.getId())),
                new Draft(null, "Dnevna", null, false, "15", null, DAY, null, TODAY, null, null, List.of(upper.getId())),
                new Draft(null, "Dnevna", STANDARD, null, "15", null, DAY, null, TODAY, null, null, List.of(upper.getId())),
                new Draft(null, "Dnevna", STANDARD, false, "-1", null, DAY, null, TODAY, null, null, List.of(upper.getId())),
                new Draft(null, "Dnevna", STANDARD, false, "15,00", null, DAY, null, TODAY, null, null, List.of(upper.getId())),
                new Draft(null, "Dnevna", STANDARD, false, "0", null, DAY, null, TODAY, null, null, List.of(upper.getId())),
                new Draft(null, "Dnevna", STANDARD, false, "15", "Odluka uprave", DAY, null, TODAY, null, null, List.of(upper.getId())),
                new Draft(null, "Dnevna", STANDARD, false, "15", null, null, null, TODAY, null, null, List.of(upper.getId())),
                new Draft(null, "Dnevna", STANDARD, false, "15", null, DAY, 3, TODAY, null, null, List.of(upper.getId())),
                new Draft(null, "Višednevna", STANDARD, false, "15", null, DATE_RANGE, null, TODAY, null, null, List.of(upper.getId())),
                new Draft(null, "Višednevna", STANDARD, false, "15", null, DATE_RANGE, 1, TODAY, null, null, List.of(upper.getId())),
                new Draft(null, "Višednevna", STANDARD, false, "15", null, DATE_RANGE, 366, TODAY, null, null, List.of(upper.getId())),
                new Draft(null, "Dnevna", STANDARD, false, "15", null, DAY, null, null, null, null, List.of(upper.getId())),
                new Draft(null, "Dnevna", STANDARD, false, "15", null, DAY, null, TODAY.minusDays(1), null, null, List.of(upper.getId())),
                new Draft(null, "Dnevna", STANDARD, false, "15", null, DAY, null, TODAY, TODAY, null, List.of(upper.getId())),
                new Draft(null, "Dnevna", STANDARD, false, "15", null, DAY, null, TODAY, null, "x".repeat(4001), List.of(upper.getId())),
                new Draft(null, "Dnevna", STANDARD, false, "15", null, DAY, null, null, null, null, List.of())))
            assertThatThrownBy(() -> catalog.create(caller("admin-a"), admin.getId(), invalid)).as(String.valueOf(invalid))
                    .isInstanceOf(IllegalArgumentException.class);

        // A new product is a draft that operators do not see.
        var created = catalog.create(caller("admin-a"), admin.getId(), new Draft(null, "  Sedmodnevna  ", STANDARD, true, "15.5", null,
                DATE_RANGE, 7, TODAY, null, " Ribolov s obale. ", List.of(upper.getId(), lower.getId())));
        assertThat(created.state()).isEqualTo(ProductState.DRAFT);
        assertThat(created.name()).isEqualTo("Sedmodnevna");
        assertThat(created.createdBy()).isEqualTo("admin-a");
        var draft = created.versions().get(0);
        assertThat(draft.state()).isEqualTo(VersionState.DRAFT);
        assertThat(draft.price()).isEqualTo("15.50");
        assertThat(draft.maxDays()).isEqualTo(7);
        assertThat(draft.membershipRequired()).isTrue();
        assertThat(draft.terms()).isEqualTo("Ribolov s obale.");
        assertThat(draft.areas()).extracting(PermitCatalog.AreaView::name).containsExactly("Vrbas – donji tok", "Vrbas – gornji tok");
        UUID product = created.id();
        assertThat(catalog.list(caller("operator-a"), operator.getId())).isEmpty();
        assertThatThrownBy(() -> catalog.get(caller("operator-a"), operator.getId(), product)).isInstanceOf(EntityNotFoundException.class);

        // The offer has no end, but the association stops managing the lower course in 100 days.
        assertThatThrownBy(() -> catalog.publish(caller("admin-a"), admin.getId(), product, new Confirm(draft.version())))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("Vrbas – donji tok")
                .hasMessageContaining("najkasnije " + TODAY.plusDays(99).format(java.time.format.DateTimeFormatter.ofPattern("dd.MM.yyyy.")));
        assertThatThrownBy(() -> catalog.saveDraft(caller("admin-a"), admin.getId(), product,
                versioned(weekly(TODAY, TODAY.plusDays(100), upper, lower), draft.version() + 1))).isInstanceOf(OptimisticLockException.class);
        var saved = catalog.saveDraft(caller("admin-a"), admin.getId(), product, versioned(weekly(TODAY, TODAY.plusDays(100), upper, lower), draft.version()));
        var published = catalog.publish(caller("admin-a"), admin.getId(), product, new Confirm(saved.versions().get(0).version()));
        assertThat(published.state()).isEqualTo(ProductState.OFFERED);
        assertThat(published.versions()).singleElement().satisfies(version -> {
            assertThat(version.state()).isEqualTo(VersionState.CURRENT);
            assertThat(version.publishedBy()).isEqualTo("admin-a");
            assertThat(version.publishedAt()).isNotNull();
            assertThat(version.effectiveUntil()).isEqualTo(TODAY.plusDays(100));
        });
        assertThatThrownBy(() -> catalog.publish(caller("admin-a"), admin.getId(), product, new Confirm(0L))).isInstanceOf(IllegalStateException.class);
        assertThat(catalog.list(caller("operator-a"), operator.getId())).singleElement().satisfies(view -> {
            assertThat(view.state()).isEqualTo(ProductState.OFFERED);
            assertThat(view.versions()).extracting(VersionView::state).containsExactly(VersionState.CURRENT);
        });

        // A price change is a new version from a later day; the published one stays as it was.
        var next = catalog.newDraft(caller("admin-a"), admin.getId(), product);
        var copy = next.versions().get(1);
        assertThat(copy.state()).isEqualTo(VersionState.DRAFT);
        assertThat(copy.validFrom()).isEqualTo(TODAY.plusDays(1));
        assertThat(copy.validUntil()).isEqualTo(TODAY.plusDays(100));
        assertThat(copy.price()).isEqualTo("15.50");
        assertThat(copy.areas()).hasSize(2);
        assertThatThrownBy(() -> catalog.newDraft(caller("admin-a"), admin.getId(), product)).isInstanceOf(IllegalStateException.class);
        var changed = catalog.saveDraft(caller("admin-a"), admin.getId(), product, new Draft(copy.version(), "Sedmodnevna", STANDARD, true, "20",
                null, DATE_RANGE, 7, TODAY.plusDays(30), null, null, List.of(upper.getId())));
        var two = catalog.publish(caller("admin-a"), admin.getId(), product, new Confirm(changed.versions().get(1).version()));
        assertThat(two.versions()).extracting(VersionView::state).containsExactly(VersionState.CURRENT, VersionState.UPCOMING);
        assertThat(two.versions().get(0).effectiveUntil()).isEqualTo(TODAY.plusDays(30));
        assertThat(two.versions().get(0).price()).isEqualTo("15.50");
        assertThat(two.versions().get(1).price()).isEqualTo("20.00");
        assertThat(two.versions().get(1).effectiveUntil()).isNull();
        var published0 = em.find(ProductVersion.class, two.versions().get(0).id());
        assertThatThrownBy(() -> published0.revise(admin, null, null, TODAY)).isInstanceOf(IllegalStateException.class);

        // A version cannot start on the same day as a published one.
        var third = catalog.newDraft(caller("admin-a"), admin.getId(), product).versions().get(2);
        var sameStart = catalog.saveDraft(caller("admin-a"), admin.getId(), product, new Draft(third.version(), "Sedmodnevna", STANDARD, true, "25",
                null, DATE_RANGE, 7, TODAY.plusDays(30), null, null, List.of(upper.getId())));
        assertThatThrownBy(() -> catalog.publish(caller("admin-a"), admin.getId(), product, new Confirm(sameStart.versions().get(2).version())))
                .isInstanceOf(IllegalStateException.class);

        // Retiring is final: no new versions, and the draft is never published.
        long productVersion = catalog.get(caller("admin-a"), admin.getId(), product).version();
        assertThatThrownBy(() -> catalog.retire(caller("operator-a"), operator.getId(), product, new Confirm(productVersion)))
                .isInstanceOf(AccessDeniedException.class);
        assertThatThrownBy(() -> catalog.retire(caller("admin-a"), admin.getId(), product, new Confirm(productVersion + 1)))
                .isInstanceOf(OptimisticLockException.class);
        var retired = catalog.retire(caller("admin-a"), admin.getId(), product, new Confirm(productVersion));
        assertThat(retired.state()).isEqualTo(ProductState.RETIRED);
        assertThat(retired.retiredBy()).isEqualTo("admin-a");
        assertThat(retired.versions()).hasSize(3);
        assertThatThrownBy(() -> catalog.retire(caller("admin-a"), admin.getId(), product, new Confirm(retired.version())))
                .isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> catalog.publish(caller("admin-a"), admin.getId(), product, new Confirm(sameStart.versions().get(2).version())))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("povučen");
        assertThat(catalog.list(caller("operator-a"), operator.getId()).get(0).versions()).hasSize(2);
    }

    @Test
    void freePermitsNeedABasisAndCoverageFollowsTheJurisdiction() {
        var a = organization("Udruženje A");
        var admin = context(Role.ASSOCIATION_ADMIN, a, "admin-a");
        // Two consecutive periods of jurisdiction cover an offer without end.
        var renewed = area("Vrbas", a, TODAY.minusYears(1), TODAY.plusDays(50));
        jurisdiction(renewed, a, TODAY.plusDays(50), null);
        // The association takes over this area only in ten days.
        var later = area("Pliva", a, TODAY.plusDays(10), null);

        var free = catalog.create(caller("admin-a"), admin.getId(), new Draft(null, "Godišnja za djecu", STANDARD, true, "0",
                " Odluka skupštine 3/2026 ", CALENDAR_YEAR, null, TODAY, null, null, List.of(renewed.getId())));
        assertThat(free.versions().get(0).price()).isEqualTo("0.00");
        assertThat(free.versions().get(0).exemptionBasis()).isEqualTo("Odluka skupštine 3/2026");
        var offered = catalog.publish(caller("admin-a"), admin.getId(), free.id(), new Confirm(free.versions().get(0).version()));
        assertThat(offered.state()).isEqualTo(ProductState.OFFERED);

        var tourist = catalog.create(caller("admin-a"), admin.getId(), new Draft(null, "Turistička dnevna", TOURIST, false, "30", null,
                DAY, null, TODAY, null, null, List.of(later.getId())));
        assertThatThrownBy(() -> catalog.publish(caller("admin-a"), admin.getId(), tourist.id(), new Confirm(tourist.versions().get(0).version())))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("na prvi dan ponude");
        var moved = catalog.saveDraft(caller("admin-a"), admin.getId(), tourist.id(), new Draft(tourist.versions().get(0).version(), "Turistička dnevna",
                TOURIST, false, "30", null, DAY, null, TODAY.plusDays(10), null, null, List.of(later.getId())));
        var upcoming = catalog.publish(caller("admin-a"), admin.getId(), tourist.id(), new Confirm(moved.versions().get(0).version()));
        assertThat(upcoming.state()).isEqualTo(ProductState.UPCOMING);
        assertThat(upcoming.versions().get(0).purpose()).isEqualTo(TOURIST);
        assertThat(upcoming.versions().get(0).membershipRequired()).isFalse();

        // With no area chosen, the permit covers every area the association manages for the whole offer.
        var everywhere = catalog.create(caller("admin-a"), admin.getId(), new Draft(null, "Godišnja", STANDARD, true, "50", null,
                CALENDAR_YEAR, null, TODAY, null, null, List.of()));
        assertThat(everywhere.versions().get(0).areas()).extracting(PermitCatalog.AreaView::name).containsExactly("Vrbas");
        var fromPliva = catalog.saveDraft(caller("admin-a"), admin.getId(), everywhere.id(), new Draft(everywhere.versions().get(0).version(),
                "Godišnja", STANDARD, true, "50", null, CALENDAR_YEAR, null, TODAY.plusDays(10), null, null, null));
        assertThat(fromPliva.versions().get(0).areas()).extracting(PermitCatalog.AreaView::name).containsExactly("Pliva", "Vrbas");
        assertThat(catalog.publish(caller("admin-a"), admin.getId(), fromPliva.id(), new Confirm(fromPliva.versions().get(0).version())).state())
                .isEqualTo(ProductState.UPCOMING);

        // An association without an area has nothing to cover.
        var b = organization("Udruženje B");
        var adminB = context(Role.ASSOCIATION_ADMIN, b, "admin-b");
        assertThatThrownBy(() -> catalog.create(caller("admin-b"), adminB.getId(), new Draft(null, "Godišnja", STANDARD, true, "50", null,
                CALENDAR_YEAR, null, TODAY, null, null, List.of()))).isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("nema područja u nadležnosti");
    }

    @Test
    void anotherAssociationNeitherSeesNorChangesTheCatalog() {
        var a = organization("Udruženje A");
        var b = organization("Udruženje B");
        var adminA = context(Role.ASSOCIATION_ADMIN, a, "admin-a");
        var adminB = context(Role.ASSOCIATION_ADMIN, b, "admin-b");
        var vrbas = area("Vrbas", a, TODAY.minusYears(1), null);
        var product = catalog.create(caller("admin-a"), adminA.getId(), weekly(TODAY, null, vrbas));
        UUID id = product.id();
        long draft = product.versions().get(0).version();

        assertThat(catalog.list(caller("admin-b"), adminB.getId())).isEmpty();
        assertThat(catalog.areas(caller("admin-b"), adminB.getId())).isEmpty();
        assertThatThrownBy(() -> catalog.get(caller("admin-b"), adminB.getId(), id)).isInstanceOf(EntityNotFoundException.class);
        assertThatThrownBy(() -> catalog.saveDraft(caller("admin-b"), adminB.getId(), id, versioned(weekly(TODAY, null, vrbas), draft)))
                .isInstanceOf(EntityNotFoundException.class);
        assertThatThrownBy(() -> catalog.publish(caller("admin-b"), adminB.getId(), id, new Confirm(draft))).isInstanceOf(EntityNotFoundException.class);
        assertThatThrownBy(() -> catalog.retire(caller("admin-b"), adminB.getId(), id, new Confirm(0L))).isInstanceOf(EntityNotFoundException.class);
        // An area of another association cannot be part of a product, even if its identifier is known.
        assertThatThrownBy(() -> catalog.create(caller("admin-b"), adminB.getId(), weekly(TODAY, null, vrbas))).isInstanceOf(EntityNotFoundException.class);
        // A caller without the selected role gets nothing.
        assertThatThrownBy(() -> catalog.list(caller("admin-b"), adminA.getId())).isInstanceOf(AccessDeniedException.class);
    }

    @Test
    void httpRoutesUseTheSelectedRoleAndCsrf() throws Exception {
        var a = organization("Udruženje A");
        var admin = context(Role.ASSOCIATION_ADMIN, a, "admin-a");
        var operator = context(Role.OPERATOR, a, "operator-a");
        var vrbas = area("Vrbas", a, TODAY.minusYears(1), null);
        String body = "{\"name\":\"Dnevna\",\"purpose\":\"STANDARD\",\"membershipRequired\":true,\"price\":\"15\",\"duration\":\"DAY\","
                + "\"validFrom\":\"" + TODAY + "\",\"areaIds\":[\"" + vrbas.getId() + "\"]}";

        mvc.perform(post("/api/v1/permit-products").header("X-Access-Context", admin.getId()).with(login("admin-a"))
                .contentType("application/json").content(body)).andExpect(status().isForbidden());
        mvc.perform(post("/api/v1/permit-products").header("X-Access-Context", operator.getId()).with(csrf()).with(login("operator-a"))
                .contentType("application/json").content(body)).andExpect(status().isForbidden());
        mvc.perform(post("/api/v1/permit-products").header("X-Access-Context", admin.getId()).with(csrf()).with(login("admin-a"))
                .contentType("application/json").content(body.replace("DAY", "WEEK"))).andExpect(status().isBadRequest());
        var created = mvc.perform(post("/api/v1/permit-products").header("X-Access-Context", admin.getId()).with(csrf()).with(login("admin-a"))
                        .contentType("application/json").content(body))
                .andExpect(status().isCreated()).andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.state").value("DRAFT")).andExpect(jsonPath("$.versions[0].price").value("15.00"))
                .andExpect(jsonPath("$.versions[0].areas[0].name").value("Vrbas")).andReturn();
        String id = read(created, "$.id");
        mvc.perform(get("/api/v1/permit-products/areas").header("X-Access-Context", admin.getId()).with(login("admin-a")))
                .andExpect(status().isOk()).andExpect(jsonPath("$[0].name").value("Vrbas")).andExpect(jsonPath("$[0].jurisdictions[0].validUntil").isEmpty());
        mvc.perform(get("/api/v1/permit-products").header("X-Access-Context", operator.getId()).with(login("operator-a")))
                .andExpect(status().isOk()).andExpect(jsonPath("$.length()").value(0));
        mvc.perform(post("/api/v1/permit-products/" + id + "/draft/publication").header("X-Access-Context", admin.getId()).with(csrf()).with(login("admin-a"))
                .contentType("application/json").content("{\"version\":5}")).andExpect(status().isConflict());
        mvc.perform(post("/api/v1/permit-products/" + id + "/draft/publication").header("X-Access-Context", admin.getId()).with(csrf()).with(login("admin-a"))
                        .contentType("application/json").content("{\"version\":0}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.state").value("OFFERED")).andExpect(jsonPath("$.versions[0].state").value("CURRENT"));
        mvc.perform(get("/api/v1/permit-products/" + id).header("X-Access-Context", operator.getId()).with(login("operator-a")))
                .andExpect(status().isOk()).andExpect(jsonPath("$.versions[0].publishedBy").value("admin-a"));
        mvc.perform(post("/api/v1/permit-products/" + id + "/draft").header("X-Access-Context", admin.getId()).with(csrf()).with(login("admin-a")))
                .andExpect(status().isCreated()).andExpect(jsonPath("$.versions[1].state").value("DRAFT"));
        mvc.perform(put("/api/v1/permit-products/" + id + "/draft").header("X-Access-Context", admin.getId()).with(csrf()).with(login("admin-a"))
                        .contentType("application/json").content(body.replace("{\"name\"", "{\"version\":0,\"name\"").replace("\"15\"", "\"0\"")))
                .andExpect(status().isBadRequest());
        mvc.perform(post("/api/v1/permit-products/" + id + "/retire").header("X-Access-Context", admin.getId()).with(csrf()).with(login("admin-a"))
                        .contentType("application/json").content("{\"version\":0}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.state").value("RETIRED"));
        mvc.perform(get("/api/v1/permit-products/" + UUID.randomUUID()).header("X-Access-Context", admin.getId()).with(login("admin-a")))
                .andExpect(status().isNotFound());
        mvc.perform(get("/api/v1/permit-products").with(login("admin-a"))).andExpect(status().isBadRequest());
    }

    private static Draft versioned(Draft draft, long version) {
        return new Draft(version, draft.name(), draft.purpose(), draft.membershipRequired(), draft.price(), draft.exemptionBasis(),
                draft.duration(), draft.maxDays(), draft.validFrom(), draft.validUntil(), draft.terms(), draft.areaIds());
    }
    private static Draft weekly(LocalDate from, LocalDate until, FishingArea... areas) {
        return new Draft(null, "Sedmodnevna", STANDARD, true, "15.5", null, DATE_RANGE, 7, from, until, null,
                java.util.Arrays.stream(areas).map(FishingArea::getId).toList());
    }
    private FishingArea area(String name, Organization organization, LocalDate from, LocalDate until) {
        var area = new FishingArea(name);
        em.persist(area);
        jurisdiction(area, organization, from, until);
        return area;
    }
    private void jurisdiction(FishingArea area, Organization organization, LocalDate from, LocalDate until) {
        em.persist(new AreaJurisdiction(area, organization, from.atStartOfDay(ZONE).toInstant(),
                until == null ? null : until.atStartOfDay(ZONE).toInstant(), "Rješenje 1/2026"));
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
