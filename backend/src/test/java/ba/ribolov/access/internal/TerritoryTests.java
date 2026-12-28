package ba.ribolov.access.internal;

import ba.ribolov.access.model.*;
import ba.ribolov.access.api.AccessContextView;
import ba.ribolov.access.api.Role;
import ba.ribolov.access.internal.administration.*;
import ba.ribolov.access.internal.application.AccessContextService;
import ba.ribolov.access.internal.domain.*;
import ba.ribolov.access.internal.territory.TerritoryService;
import ba.ribolov.organizations.model.*;
import ba.ribolov.waters.api.AreaManagement;
import ba.ribolov.waters.model.AreaJurisdiction;
import ba.ribolov.waters.model.FishingArea;
import jakarta.persistence.EntityManager;
import jakarta.persistence.EntityNotFoundException;
import jakarta.persistence.OptimisticLockException;
import ba.ribolov.waters.model.AreaEvent;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.YearMonth;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;
import static org.assertj.core.api.Assertions.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest
@ActiveProfiles("test")
@AutoConfigureMockMvc
@Transactional
class TerritoryTests {
    private static final String ISSUER = "https://identity.example.test";
    @Autowired EntityManager em;
    @Autowired TerritoryService service;
    @Autowired AdministrationService administration;
    @Autowired AccessContextService contexts;
    @Autowired MockMvc mvc;

    @Test
    void eventCalendarIsSignedInWithSeparateAdministrationAndInclusiveClosingDay() throws Exception {
        var club = organization("Udruženje Vrbas", OrganizationType.ASSOCIATION);
        var admin = context(Role.ASSOCIATION_ADMIN, club, "admin");
        var river = area("Vrbas", club);
        var id = service.jurisdictions(caller("admin"), admin.getId(), river.getId()).getFirst().id();
        var path = "/api/v1/admin/jurisdictions/" + id + "/events";
        var board = "/api/v1/site/calendar";
        var login = oidcLogin().idToken(t -> t.subject("admin").claim("iss", ISSUER)
                .claim("auth_time", Instant.now().getEpochSecond()));
        var reader = oidcLogin().idToken(t -> t.subject("visitor").claim("iss", ISSUER));
        var nextMonth = YearMonth.now(AreaEvent.ZONE).plusMonths(2);
        var notice = """
                {"notice":{"kind":"CLOSED_SEASON","title":"Pastrmka","firstDay":"%s","lastDay":"%s","details":"Mrijest"},
                 "reason":"Interni razlog"}
                """.formatted(nextMonth.atDay(1).minusDays(3), nextMonth.atDay(1));
        mvc.perform(get(board)).andExpect(status().isUnauthorized());
        mvc.perform(get(board).with(reader).param("month", "2027-13")).andExpect(status().isBadRequest());
        mvc.perform(post(path).with(login).header("X-Access-Context", admin.getId()).contentType("application/json")
                .content(notice)).andExpect(status().isForbidden());
        mvc.perform(post(path).with(login).with(csrf()).header("X-Access-Context", admin.getId()).contentType("application/json")
                .content(notice)).andExpect(status().isOk()).andExpect(jsonPath("$.version").value(0));
        var event = service.schedule(caller("admin"), admin.getId(), id).items().getFirst();
        mvc.perform(get(board).with(reader).param("month", nextMonth.toString())).andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "no-store")).andExpect(jsonPath("$.items.length()").value(1))
                .andExpect(jsonPath("$.items[0].title").value("Pastrmka")).andExpect(jsonPath("$.items[0].area").value("Vrbas"))
                .andExpect(jsonPath("$.items[0].lastDay").value(nextMonth.atDay(1).toString()))
                .andExpect(jsonPath("$.items[0].reason").doesNotExist()).andExpect(jsonPath("$.items[0].version").doesNotExist());
        mvc.perform(get(board).with(reader).param("month", nextMonth.plusMonths(1).toString()))
                .andExpect(jsonPath("$.items").isEmpty());
        mvc.perform(post(path + "/" + event.id() + "/withdraw").with(login).with(csrf())
                .header("X-Access-Context", admin.getId()).contentType("application/json")
                .content("{\"version\":0,\"reason\":\"Ispravka\"}")).andExpect(status().isOk());
        mvc.perform(get(board).with(reader).param("month", nextMonth.toString())).andExpect(jsonPath("$.items").isEmpty());
    }

    @Test
    void calendarValidatesLocalCompetitionTimeAndJurisdiction() {
        var club = organization("Vrbas", OrganizationType.ASSOCIATION);
        var period = new AreaJurisdiction(new FishingArea("Vrbas"), club, Instant.parse("2026-01-01T00:00:00Z"),
                Instant.parse("2026-04-01T22:00:00Z"), "Odluka");
        var day = LocalDate.of(2026, 3, 29);
        var now = Instant.parse("2026-02-21T00:00:00Z");
        var kind = AreaEvent.Kind.COMPETITION;
        assertThatThrownBy(() -> new AreaEvent(period, kind, "Kup", day, day,
                LocalTime.of(2, 30), null, now)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new AreaEvent(period,
                AreaEvent.Kind.SEASON_OPENING, "Šaran", day.plusDays(4), day.plusDays(4), null, null, now))
                .isInstanceOf(IllegalArgumentException.class);
        var race = new AreaEvent(period, kind, "Kup", day, day, LocalTime.of(8, 30), null, now);
        assertThat(race.getStartsAt()).isEqualTo("2026-03-29T06:30:00Z");
    }

    @Test
    void systemAdminRecordsAreasAndJurisdictionWithHistoryAndAudit() {
        var sys = context(Role.SYSTEM_ADMIN, null, "system");
        var first = organization("Udruženje A", OrganizationType.ASSOCIATION);
        var second = organization("Udruženje B", OrganizationType.ASSOCIATION);
        var third = organization("Udruženje C", OrganizationType.ASSOCIATION);
        var federation = organization("Savez", OrganizationType.FEDERATION);
        var adminA = context(Role.ASSOCIATION_ADMIN, first, "admin-a");
        var adminC = context(Role.ASSOCIATION_ADMIN, third, "admin-c");

        var created = service.createArea(caller("system"), sys.getId(), new AreaManagement.Create("  Vrbas "), "Evidencija nadležnosti");
        assertThat(created.name()).isEqualTo("Vrbas");
        assertThat(created.jurisdiction()).isNull();
        var renamed = service.updateArea(caller("system"), sys.getId(), created.id(),
                new AreaManagement.Update(created.version(), "Vrbas – gornji tok"), "Preciziranje naziva");
        em.flush();
        em.clear(); // Load the area as a separate HTTP transaction would; the version lock applies to loaded rows.
        var assigned = service.assignJurisdiction(caller("system"), sys.getId(), created.id(),
                new AreaManagement.AssignJurisdiction(renamed.version(), first.getId(), null, null, "Rješenje 01/26"), "Potvrđena nadležnost");
        assertThat(assigned.jurisdiction().organization().id()).isEqualTo(first.getId());
        assertThat(assigned.version()).isGreaterThan(renamed.version());

        assertThatThrownBy(() -> service.assignJurisdiction(caller("system"), sys.getId(), created.id(),
                new AreaManagement.AssignJurisdiction(renamed.version(), second.getId(), null, null, "Rješenje"), "Zastarjelo"))
                .isInstanceOf(OptimisticLockException.class);
        assertThatThrownBy(() -> service.assignJurisdiction(caller("system"), sys.getId(), created.id(),
                new AreaManagement.AssignJurisdiction(assigned.version(), first.getId(), null, null, "Rješenje"), "Isto udruženje"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> service.assignJurisdiction(caller("system"), sys.getId(), created.id(),
                new AreaManagement.AssignJurisdiction(assigned.version(), federation.getId(), null, null, "Rješenje"), "Pogrešan tip"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> service.assignJurisdiction(caller("system"), sys.getId(), created.id(),
                new AreaManagement.AssignJurisdiction(assigned.version(), second.getId(), Instant.now().minusSeconds(60), null, "Rješenje"), "Retroaktivno"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> service.createArea(caller("admin-a"), adminA.getId(), new AreaManagement.Create("Neovlašteno"), "Test"))
                .isInstanceOf(AccessDeniedException.class);

        var moved = service.assignJurisdiction(caller("system"), sys.getId(), created.id(),
                new AreaManagement.AssignJurisdiction(assigned.version(), second.getId(), null, null, "Rješenje 02/26"), "Promjena upravljača");
        assertThat(moved.jurisdiction().organization().id()).isEqualTo(second.getId());
        em.flush();
        em.clear(); // Reload the relations as a later request would.
        var history = service.jurisdictions(caller("system"), sys.getId(), created.id());
        assertThat(history).extracting(j -> j.organization().id()).containsExactly(second.getId(), first.getId());
        assertThat(history.get(1).validUntil()).isEqualTo(history.get(0).validFrom());
        assertThat(em.find(FishingArea.class, created.id()).getJurisdictions()).hasSize(2);

        // The previous manager keeps its own closed period; an unrelated association sees nothing.
        assertThat(service.areas(caller("admin-a"), adminA.getId(), "", 0).items()).singleElement()
                .satisfies(area -> assertThat(area.jurisdiction().validUntil()).isNotNull());
        assertThat(service.jurisdictions(caller("admin-a"), adminA.getId(), created.id())).hasSize(1);
        assertThat(service.areas(caller("admin-c"), adminC.getId(), "", 0).items()).isEmpty();
        assertThatThrownBy(() -> service.jurisdictions(caller("admin-c"), adminC.getId(), created.id()))
                .isInstanceOf(EntityNotFoundException.class);
        assertThat(service.areas(caller("system"), sys.getId(), "gornji", 0).items()).hasSize(1);
        assertThat(service.areas(caller("system"), sys.getId(), "donji", 0).items()).isEmpty();

        var events = administration.events(caller("system"), sys.getId(), 0).items();
        assertThat(events).extracting(AdminViews.Event::action)
                .containsExactlyInAnyOrder("AREA_CREATED", "AREA_UPDATED", "JURISDICTION_ASSIGNED", "JURISDICTION_ASSIGNED");
        assertThat(events).allSatisfy(event -> assertThat(event.area()).isEqualTo("Vrbas – gornji tok"));
    }

    @Test
    void associationAdminAuthorizesOnlyOwnWardensInOwnAreas() {
        var sys = context(Role.SYSTEM_ADMIN, null, "system");
        var a = organization("Udruženje A", OrganizationType.ASSOCIATION);
        var b = organization("Udruženje B", OrganizationType.ASSOCIATION);
        var adminA = context(Role.ASSOCIATION_ADMIN, a, "admin-a");
        var adminB = context(Role.ASSOCIATION_ADMIN, b, "admin-b");
        var wardenA = context(Role.WARDEN, a, "warden-a");
        var wardenB = context(Role.WARDEN, b, "warden-b");
        var operatorA = context(Role.OPERATOR, a, "operator-a");
        var mine = area("Vrbas", a);
        var foreign = area("Sana", b);
        var unmanaged = new FishingArea("Bez upravljača");
        em.persist(unmanaged); em.flush();

        var granted = service.grant(caller("admin-a"), adminA.getId(),
                new TerritoryService.Grant(wardenA.getId(), mine.getId(), null, null, "Raspored za sezonu"));
        assertThat(granted.status()).isEqualTo("ACTIVE");
        assertThat(granted.warden().id()).isEqualTo(wardenA.getUser().getId());
        assertThat(granted.area().name()).isEqualTo("Vrbas");

        assertThatThrownBy(() -> service.grant(caller("admin-a"), adminA.getId(),
                new TerritoryService.Grant(wardenA.getId(), mine.getId(), null, null, "Duplikat"))).isInstanceOf(IllegalStateException.class);
        for (var forbidden : java.util.List.of(
                new TerritoryService.Grant(wardenB.getId(), mine.getId(), null, null, "Tuđi ribočuvar"),
                new TerritoryService.Grant(wardenA.getId(), foreign.getId(), null, null, "Tuđe područje"),
                new TerritoryService.Grant(wardenA.getId(), unmanaged.getId(), null, null, "Područje bez nadležnosti"),
                new TerritoryService.Grant(operatorA.getId(), mine.getId(), null, null, "Nije ribočuvar"),
                new TerritoryService.Grant(UUID.randomUUID(), mine.getId(), null, null, "Nepostojeća dodjela")))
            assertThatThrownBy(() -> service.grant(caller("admin-a"), adminA.getId(), forbidden)).isInstanceOf(EntityNotFoundException.class);
        assertThatThrownBy(() -> service.grant(caller("system"), sys.getId(),
                new TerritoryService.Grant(wardenA.getId(), mine.getId(), null, null, "Sistemski nivo"))).isInstanceOf(AccessDeniedException.class);
        assertThatThrownBy(() -> service.grant(caller("admin-a"), adminA.getId(),
                new TerritoryService.Grant(wardenA.getId(), mine.getId(), Instant.now().minusSeconds(120), null, "Retroaktivno")))
                .isInstanceOf(IllegalArgumentException.class);

        assertThat(service.authorizations(caller("admin-a"), adminA.getId(), 0).items()).extracting(TerritoryService.Authorization::id).containsExactly(granted.id());
        assertThat(service.authorizations(caller("admin-b"), adminB.getId(), 0).items()).isEmpty();
        assertThat(service.authorizations(caller("system"), sys.getId(), 0).items()).hasSize(1);
        assertThat(service.wardens(caller("admin-a"), adminA.getId(), 0).items()).extracting(AdminViews.Assignment::id).containsExactly(wardenA.getId());
        assertThatThrownBy(() -> service.wardens(caller("system"), sys.getId(), 0)).isInstanceOf(AccessDeniedException.class);

        assertThatThrownBy(() -> service.revoke(caller("admin-b"), adminB.getId(), granted.id(), new AdminViews.Revoke(granted.version(), "Tuđe")))
                .isInstanceOf(EntityNotFoundException.class);
        assertThatThrownBy(() -> service.revoke(caller("system"), sys.getId(), granted.id(), new AdminViews.Revoke(granted.version(), "Sistemski nivo")))
                .isInstanceOf(AccessDeniedException.class);
        assertThatThrownBy(() -> service.revoke(caller("admin-a"), adminA.getId(), granted.id(), new AdminViews.Revoke(-1L, "Zastarjelo")))
                .isInstanceOf(OptimisticLockException.class);
        var revoked = service.revoke(caller("admin-a"), adminA.getId(), granted.id(), new AdminViews.Revoke(granted.version(), "Promjena rasporeda"));
        assertThat(revoked.status()).isEqualTo("REVOKED");
        assertThat(revoked.revokedAt()).isNotNull();
        assertThatThrownBy(() -> service.revoke(caller("admin-a"), adminA.getId(), granted.id(), new AdminViews.Revoke(revoked.version(), "Ponovo")))
                .isInstanceOf(IllegalStateException.class);
        // A revoked record stays as history and does not block a new authorization.
        assertThat(service.grant(caller("admin-a"), adminA.getId(),
                new TerritoryService.Grant(wardenA.getId(), mine.getId(), null, null, "Novi raspored")).status()).isEqualTo("ACTIVE");
        assertThat(service.authorizations(caller("admin-a"), adminA.getId(), 0).items()).hasSize(2);

        var events = administration.events(caller("admin-a"), adminA.getId(), 0).items();
        assertThat(events).extracting(AdminViews.Event::action).containsExactlyInAnyOrder("TERRITORY_GRANTED", "TERRITORY_REVOKED", "TERRITORY_GRANTED");
        assertThat(events).allSatisfy(event -> { assertThat(event.area()).isEqualTo("Vrbas"); assertThat(event.role()).isEqualTo(Role.WARDEN); });
        assertThat(administration.events(caller("admin-b"), adminB.getId(), 0).items()).isEmpty();
    }

    @Test
    void areasListTheirResponsibleWardensSeveralPerArea() throws Exception {
        var sys = context(Role.SYSTEM_ADMIN, null, "system");
        var a = organization("Udruženje A", OrganizationType.ASSOCIATION);
        var b = organization("Udruženje B", OrganizationType.ASSOCIATION);
        var adminA = context(Role.ASSOCIATION_ADMIN, a, "admin-a");
        var adminB = context(Role.ASSOCIATION_ADMIN, b, "admin-b");
        var first = context(Role.WARDEN, a, "warden-first");
        var second = context(Role.WARDEN, a, "warden-second");
        var vrbas = area("Vrbas", a);
        var pliva = area("Pliva", a);
        service.grant(caller("admin-a"), adminA.getId(), new TerritoryService.Grant(first.getId(), vrbas.getId(), null, null, "Raspored"));
        var replaced = service.grant(caller("admin-a"), adminA.getId(), new TerritoryService.Grant(second.getId(), vrbas.getId(), null, null, "Raspored"));
        service.grant(caller("admin-a"), adminA.getId(), new TerritoryService.Grant(second.getId(), pliva.getId(), Instant.now().plusSeconds(3600), null, "Smjena"));

        var rows = service.areasWithWardens(caller("admin-a"), adminA.getId(), "", 0).items();
        assertThat(rows).extracting(TerritoryService.AreaRow::name).containsExactly("Pliva", "Vrbas");
        assertThat(rows.get(1).wardens()).extracting(w -> w.warden().displayName()).containsExactly("warden-first", "warden-second");
        assertThat(rows.get(0).wardens()).singleElement().satisfies(w -> assertThat(w.status()).isEqualTo("SCHEDULED"));

        // A revoked authorization leaves the column; the area's jurisdiction is unchanged.
        service.revoke(caller("admin-a"), adminA.getId(), replaced.id(), new AdminViews.Revoke(replaced.version(), "Premještaj"));
        assertThat(service.areasWithWardens(caller("admin-a"), adminA.getId(), "Vrbas", 0).items()).singleElement()
                .satisfies(row -> assertThat(row.wardens()).extracting(w -> w.warden().displayName()).containsExactly("warden-first"));
        assertThat(service.areasWithWardens(caller("system"), sys.getId(), "", 0).items()).hasSize(2);
        assertThat(service.areasWithWardens(caller("admin-b"), adminB.getId(), "", 0).items()).isEmpty();

        mvc.perform(get("/api/v1/admin/areas").param("search", "Vrbas").header("X-Access-Context", adminA.getId())
                        .with(oidcLogin().idToken(t -> t.subject("admin-a").claim("iss", ISSUER).claim("auth_time", Instant.now().getEpochSecond()))))
                .andExpect(status().isOk()).andExpect(jsonPath("$.items[0].wardens[0].warden.displayName").value("warden-first"))
                .andExpect(jsonPath("$.items[0].wardens[0].status").value("ACTIVE"));
    }

    @Test
    void wardenWorksOnlyWhileAuthorizationRoleAndJurisdictionAreInEffect() {
        var sys = context(Role.SYSTEM_ADMIN, null, "system");
        var a = organization("Udruženje A", OrganizationType.ASSOCIATION);
        var b = organization("Udruženje B", OrganizationType.ASSOCIATION);
        var adminA = context(Role.ASSOCIATION_ADMIN, a, "admin-a");
        var warden = context(Role.WARDEN, a, "warden-a");
        var transferred = area("Vrbas", a);
        var later = area("Pliva", a);
        var revokedArea = area("Ugar", a);

        assertThat(areasOf("warden-a")).isEmpty();
        var current = service.grant(caller("admin-a"), adminA.getId(),
                new TerritoryService.Grant(warden.getId(), transferred.getId(), null, Instant.now().plusSeconds(7200), "Raspored"));
        var scheduled = service.grant(caller("admin-a"), adminA.getId(),
                new TerritoryService.Grant(warden.getId(), later.getId(), Instant.now().plusSeconds(3600), null, "Naredna smjena"));
        var temporary = service.grant(caller("admin-a"), adminA.getId(),
                new TerritoryService.Grant(warden.getId(), revokedArea.getId(), null, null, "Zamjena"));
        assertThat(scheduled.status()).isEqualTo("SCHEDULED");
        assertThat(areasOf("warden-a")).extracting(AccessContextView.AreaView::name).containsExactly("Ugar", "Vrbas");
        assertThat(areasOf("warden-a").get(1).validUntil()).isEqualTo(current.validUntil());
        assertThat(contexts.available(ISSUER, "admin-a")).singleElement().satisfies(context -> assertThat(context.areas()).isEmpty());

        service.revoke(caller("admin-a"), adminA.getId(), temporary.id(), new AdminViews.Revoke(temporary.version(), "Kraj zamjene"));
        assertThat(areasOf("warden-a")).extracting(AccessContextView.AreaView::name).containsExactly("Vrbas");

        // A change of the managing association ends the access without touching the stored authorization.
        service.assignJurisdiction(caller("system"), sys.getId(), transferred.getId(),
                new AreaManagement.AssignJurisdiction(transferred.getVersion(), b.getId(), null, null, "Rješenje 03/26"), "Promjena upravljača");
        assertThat(areasOf("warden-a")).isEmpty();
        assertThat(service.authorizations(caller("admin-a"), adminA.getId(), 0).items())
                .filteredOn(item -> item.id().equals(current.id())).singleElement()
                .satisfies(item -> { assertThat(item.status()).isEqualTo("NO_JURISDICTION"); assertThat(item.revokedAt()).isNull(); });
        assertThatThrownBy(() -> service.grant(caller("admin-a"), adminA.getId(),
                new TerritoryService.Grant(warden.getId(), transferred.getId(), Instant.now().plusSeconds(10800), null, "Nakon prenosa")))
                .isInstanceOf(IllegalArgumentException.class);

        // Revoking the role removes the whole context; the scheduled authorization can no longer start.
        administration.revoke(caller("admin-a"), adminA.getId(), warden.getId(), new AdminViews.Revoke(warden.getVersion(), "Prestanak angažmana"));
        assertThat(contexts.available(ISSUER, "warden-a")).isEmpty();
        assertThat(service.authorizations(caller("admin-a"), adminA.getId(), 0).items())
                .filteredOn(item -> item.id().equals(scheduled.id())).singleElement()
                .satisfies(item -> assertThat(item.status()).isEqualTo("ROLE_INACTIVE"));
        assertThatThrownBy(() -> service.grant(caller("admin-a"), adminA.getId(),
                new TerritoryService.Grant(warden.getId(), later.getId(), null, null, "Opozvana uloga")))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void domainRejectsNonWardensNonAssociationsAndEmptyPeriods() {
        var association = organization("Udruženje", OrganizationType.ASSOCIATION);
        var federation = organization("Savez", OrganizationType.FEDERATION);
        var operator = context(Role.OPERATOR, association, "operator");
        var warden = context(Role.WARDEN, association, "warden");
        var area = new FishingArea("Vrbas");
        var now = Instant.now();
        assertThatThrownBy(() -> new FishingArea(" ")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new AreaJurisdiction(area, federation, now, null, "Rješenje")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new AreaJurisdiction(area, association, now, now, "Rješenje")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new AreaJurisdiction(area, association, now, null, " ")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new TerritorialAuthorization(operator, area, now, null)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new TerritorialAuthorization(warden, area, now, now)).isInstanceOf(IllegalArgumentException.class);
        var authorization = new TerritorialAuthorization(warden, area, now, now.plusSeconds(60));
        assertThat(authorization.includes(now)).isTrue();
        assertThat(authorization.includes(now.plusSeconds(60))).isFalse();
        authorization.revoke(now.plusSeconds(30));
        assertThat(authorization.includes(now.plusSeconds(30))).isFalse();
        var jurisdiction = new AreaJurisdiction(area, association, now, null, "Rješenje");
        assertThatThrownBy(() -> jurisdiction.endAt(now)).isInstanceOf(IllegalArgumentException.class);
        jurisdiction.endAt(now.plusSeconds(60));
        assertThatThrownBy(() -> jurisdiction.endAt(now.plusSeconds(120))).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void httpWritesRequireCsrfAndFreshLogin() throws Exception {
        var sys = context(Role.SYSTEM_ADMIN, null, "system");
        String body = "{\"name\":\"Vrbas\",\"reason\":\"Evidencija\"}";
        mvc.perform(post("/api/v1/admin/areas").header("X-Access-Context", sys.getId())
                        .with(oidcLogin().idToken(t -> t.subject("system").claim("iss", ISSUER).claim("auth_time", Instant.now().getEpochSecond())))
                        .contentType("application/json").content(body))
                .andExpect(status().isForbidden());
        mvc.perform(post("/api/v1/admin/areas").header("X-Access-Context", sys.getId()).with(csrf())
                        .with(oidcLogin().idToken(t -> t.subject("system").claim("iss", ISSUER).claim("auth_time", Instant.now().minusSeconds(301).getEpochSecond())))
                        .contentType("application/json").content(body))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.reauthenticate").value(true));
        mvc.perform(post("/api/v1/admin/areas").header("X-Access-Context", sys.getId()).with(csrf())
                        .with(oidcLogin().idToken(t -> t.subject("system").claim("iss", ISSUER).claim("auth_time", Instant.now().getEpochSecond())))
                        .contentType("application/json").content(body))
                .andExpect(status().isCreated()).andExpect(jsonPath("$.name").value("Vrbas"))
                .andExpect(header().string("Cache-Control", "no-store"));
        mvc.perform(get("/api/v1/admin/territories").header("X-Access-Context", sys.getId())
                        .with(oidcLogin().idToken(t -> t.subject("system").claim("iss", ISSUER).claim("auth_time", Instant.now().getEpochSecond()))))
                .andExpect(status().isOk()).andExpect(jsonPath("$.items").isEmpty());
        mvc.perform(post("/api/v1/admin/territories").header("X-Access-Context", sys.getId()).with(csrf())
                        .with(oidcLogin().idToken(t -> t.subject("system").claim("iss", ISSUER).claim("auth_time", Instant.now().getEpochSecond())))
                        .contentType("application/json").content("{\"assignmentId\":\"" + sys.getId() + "\",\"areaId\":\"" + UUID.randomUUID() + "\",\"reason\":\"Test\"}"))
                .andExpect(status().isForbidden());
    }

    private java.util.List<AccessContextView.AreaView> areasOf(String subject) {
        return contexts.available(ISSUER, subject).stream().filter(context -> context.role() == Role.WARDEN)
                .findFirst().map(AccessContextView::areas).orElseThrow();
    }
    private AdminCaller caller(String subject) { return new AdminCaller(ISSUER, subject,  Instant.now()); }
    private Organization organization(String name, OrganizationType type) { var o = new Organization(name, type, null, null); em.persist(o); return o; }
    private FishingArea area(String name, Organization manager) {
        var area = new FishingArea(name);
        em.persist(area);
        em.persist(new AreaJurisdiction(area, manager, Instant.now().minusSeconds(3600), null, "Rješenje o nadležnosti"));
        em.flush();
        return area;
    }
    private RoleAssignment context(Role role, Organization org, String subject) {
        var user = new ApplicationUser(ISSUER, subject);
        user.updateProfile(subject, true);
        em.persist(user);
        var grant = new RoleAssignment(user, role, org, Instant.now().minusSeconds(60), null);
        em.persist(grant); em.flush(); return grant;
    }
}
