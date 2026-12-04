package ba.ribolov.access.internal;

import ba.ribolov.access.api.AccessContextView;
import ba.ribolov.access.api.Role;
import ba.ribolov.access.internal.administration.*;
import ba.ribolov.access.internal.application.AccessContextService;
import ba.ribolov.access.internal.territory.TerritoryService;
import ba.ribolov.waters.api.AreaManagement;
import jakarta.persistence.EntityNotFoundException;
import java.sql.*;
import java.time.Instant;
import java.util.*;
import javax.sql.DataSource;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.test.context.ActiveProfiles;
import static org.assertj.core.api.Assertions.*;

@SpringBootTest(properties = {
        "spring.datasource.url=${IT_DATABASE_URL}", "spring.datasource.username=${IT_DATABASE_USERNAME}",
        "spring.datasource.password=${IT_DATABASE_PASSWORD}", "spring.flyway.enabled=true",
        "spring.flyway.url=${IT_DATABASE_URL}", "spring.flyway.user=${IT_MIGRATION_USERNAME}",
        "spring.flyway.password=${IT_MIGRATION_PASSWORD}", "spring.jpa.hibernate.ddl-auto=validate",
        "ribolov.database.identity-context=true"
})
@ActiveProfiles("test")
class PostgresTerritoryIT {
    private static final String ISSUER = "https://identity.example.test";
    @Autowired TerritoryService service;
    @Autowired AdministrationService administration;
    @Autowired AccessContextService contexts;
    @Autowired DataSource runtime;
    private Connection owner;
    private final List<UUID> users = new ArrayList<>(), organizations = new ArrayList<>(), areas = new ArrayList<>();
    private UUID sys, adminA, adminB, wardenA, wardenB, a, b, federation;
    private UUID sysContext, aContext, bContext, wardenARole, wardenBRole, operatorARole, areaA, areaB, jurisdictionA;

    @BeforeEach
    void fixtures() throws Exception {
        owner = DriverManager.getConnection(System.getenv("IT_DATABASE_URL"), System.getenv("IT_MIGRATION_USERNAME"), System.getenv("IT_MIGRATION_PASSWORD"));
        sys = user("System"); adminA = user("Admin A"); adminB = user("Admin B");
        wardenA = user("Čuvar A"); wardenB = user("Čuvar B");
        a = organization("A", "ASSOCIATION"); b = organization("B", "ASSOCIATION"); federation = organization("Savez", "FEDERATION");
        sysContext = role(sys, null, "SYSTEM_ADMIN");
        aContext = role(adminA, a, "ASSOCIATION_ADMIN");
        bContext = role(adminB, b, "ASSOCIATION_ADMIN");
        wardenARole = role(wardenA, a, "WARDEN");
        wardenBRole = role(wardenB, b, "WARDEN");
        operatorARole = role(user("Operater A"), a, "OPERATOR");
        areaA = area("Područje A"); areaB = area("Područje B");
        jurisdictionA = jurisdiction(areaA, a);
        jurisdiction(areaB, b);
    }
    @AfterEach
    void cleanup() throws Exception {
        if (owner == null) return;
        try {
            for (UUID id : users) execute("DELETE FROM access.administration_event WHERE actor_id = ? OR target_user_id = ?", id, id);
            for (UUID id : areas) {
                execute("DELETE FROM access.territorial_authorization WHERE area_id = ?", id);
                execute("DELETE FROM waters.area_jurisdiction WHERE area_id = ?", id);
                execute("DELETE FROM waters.fishing_area WHERE id = ?", id);
            }
            for (UUID id : users) execute("DELETE FROM access.role_assignment WHERE user_id = ?", id);
            for (UUID id : organizations) execute("DELETE FROM organizations.organization WHERE id = ?", id);
            for (UUID id : users) execute("DELETE FROM access.application_user WHERE id = ?", id);
        } finally { owner.close(); users.clear(); organizations.clear(); areas.clear(); }
    }

    @Test
    void applicationRecordsJurisdictionAndAuthorizesWardensWithRuntimeAccount() {
        var created = service.createArea(caller(sys), sysContext, new AreaManagement.Create("Novo područje"), "Evidencija");
        areas.add(created.id());
        var assigned = service.assignJurisdiction(caller(sys), sysContext, created.id(),
                new AreaManagement.AssignJurisdiction(created.version(), a, null, null, "Rješenje 01/26"), "Potvrđena nadležnost");
        assertThat(assigned.version()).isGreaterThan(created.version());
        assertThat(service.areas(caller(adminA), aContext, "", 0).items()).extracting(AreaManagement.View::id).containsExactlyInAnyOrder(areaA, created.id());
        assertThat(service.areas(caller(adminB), bContext, "", 0).items()).extracting(AreaManagement.View::id).containsExactly(areaB);
        assertThat(service.wardens(caller(adminA), aContext, 0).items()).extracting(AdminViews.Assignment::id).containsExactly(wardenARole);

        var granted = service.grant(caller(adminA), aContext, new TerritoryService.Grant(wardenARole, created.id(), null, null, "Raspored"));
        assertThat(granted.status()).isEqualTo("ACTIVE");
        for (var forbidden : List.of(new TerritoryService.Grant(wardenBRole, created.id(), null, null, "Tuđi ribočuvar"),
                new TerritoryService.Grant(wardenARole, areaB, null, null, "Tuđe područje"),
                new TerritoryService.Grant(operatorARole, created.id(), null, null, "Nije ribočuvar")))
            assertThatThrownBy(() -> service.grant(caller(adminA), aContext, forbidden)).isInstanceOf(EntityNotFoundException.class);
        assertThatThrownBy(() -> service.grant(caller(sys), sysContext, new TerritoryService.Grant(wardenARole, created.id(), null, null, "Sistemski nivo")))
                .isInstanceOf(AccessDeniedException.class);
        assertThatThrownBy(() -> service.grant(caller(adminA), aContext, new TerritoryService.Grant(wardenARole, created.id(), null, null, "Duplikat")))
                .isInstanceOf(IllegalStateException.class);
        assertThat(service.authorizations(caller(adminA), aContext, 0).items()).extracting(TerritoryService.Authorization::id).containsExactly(granted.id());
        assertThat(service.authorizations(caller(adminB), bContext, 0).items()).isEmpty();
        assertThat(service.authorizations(caller(sys), sysContext, 0).items()).extracting(TerritoryService.Authorization::id).contains(granted.id());
        assertThatThrownBy(() -> service.revoke(caller(adminB), bContext, granted.id(), new AdminViews.Revoke(granted.version(), "Tuđe")))
                .isInstanceOf(EntityNotFoundException.class);
        assertThat(areasOf(wardenA)).extracting(AccessContextView.AreaView::id).containsExactly(created.id());
        assertThat(areasOf(wardenB)).isEmpty();

        // The new manager takes over; the previous association keeps only its closed period.
        service.assignJurisdiction(caller(sys), sysContext, created.id(),
                new AreaManagement.AssignJurisdiction(assigned.version(), b, null, null, "Rješenje 02/26"), "Promjena upravljača");
        assertThat(areasOf(wardenA)).isEmpty();
        assertThat(service.authorizations(caller(adminA), aContext, 0).items()).singleElement()
                .satisfies(item -> assertThat(item.status()).isEqualTo("NO_JURISDICTION"));
        assertThat(service.jurisdictions(caller(sys), sysContext, created.id())).hasSize(2);
        assertThat(service.jurisdictions(caller(adminA), aContext, created.id())).singleElement()
                .satisfies(period -> assertThat(period.validUntil()).isNotNull());
        assertThat(service.areas(caller(adminB), bContext, "", 0).items()).extracting(AreaManagement.View::id).containsExactlyInAnyOrder(areaB, created.id());

        var revoked = service.revoke(caller(adminA), aContext, granted.id(), new AdminViews.Revoke(granted.version(), "Opoziv"));
        assertThat(revoked.status()).isEqualTo("REVOKED");
        assertThat(administration.events(caller(adminA), aContext, 0).items()).extracting(AdminViews.Event::action)
                .containsExactlyInAnyOrder("JURISDICTION_ASSIGNED", "TERRITORY_GRANTED", "TERRITORY_REVOKED");
        assertThat(administration.events(caller(adminA), aContext, 0).items()).allSatisfy(event -> assertThat(event.area()).isEqualTo("Novo područje"));
        assertThat(administration.events(caller(sys), sysContext, 0).items()).filteredOn(event -> "Novo područje".equals(event.area()))
                .extracting(AdminViews.Event::action).containsExactlyInAnyOrder("AREA_CREATED", "JURISDICTION_ASSIGNED", "JURISDICTION_ASSIGNED", "TERRITORY_GRANTED", "TERRITORY_REVOKED");
    }

    @Test
    void failedAuditValidationRollsBackTheAuthorization() throws Exception {
        assertThatThrownBy(() -> service.grant(caller(adminA), aContext, new TerritoryService.Grant(wardenARole, areaA, null, null, " ")))
                .isInstanceOf(IllegalArgumentException.class);
        assertThat(ownerCount("SELECT count(*) FROM access.territorial_authorization WHERE area_id = '" + areaA + "'")).isZero();
        assertThat(service.authorizations(caller(adminA), aContext, 0).items()).isEmpty();
    }

    @Test
    void wardenSeesOnlyOwnEffectiveAreas() throws Exception {
        UUID authorization = UUID.randomUUID();
        execute("INSERT INTO access.territorial_authorization(id,assignment_id,area_id,valid_from) VALUES (?,?,?,CURRENT_TIMESTAMP - interval '30 minutes')",
                authorization, wardenARole, areaA);
        assertThat(areasOf(wardenA)).singleElement().satisfies(area -> {
            assertThat(area.id()).isEqualTo(areaA); assertThat(area.name()).isEqualTo("Područje A"); assertThat(area.validUntil()).isNull();
        });
        assertThat(areasOf(wardenB)).isEmpty();
        try (var connection = runtime.getConnection()) {
            connection.setAutoCommit(false);
            // Without a verified identity nothing is visible.
            for (String table : List.of("waters.fishing_area", "waters.area_jurisdiction", "access.territorial_authorization"))
                assertThat(count(connection, "SELECT count(*) FROM " + table)).isZero();
            connection.rollback();
            identity(connection, wardenA);
            assertThat(count(connection, "SELECT count(*) FROM waters.fishing_area")).isEqualTo(1);
            assertThat(count(connection, "SELECT count(*) FROM waters.area_jurisdiction")).isEqualTo(1);
            assertThat(count(connection, "SELECT count(*) FROM access.territorial_authorization")).isEqualTo(1);
            connection.rollback();
            identity(connection, wardenB);
            for (String table : List.of("waters.fishing_area", "waters.area_jurisdiction", "access.territorial_authorization"))
                assertThat(count(connection, "SELECT count(*) FROM " + table)).isZero();
            connection.rollback();
            // A warden cannot write an authorization for themselves.
            identity(connection, wardenA);
            try (var q = connection.prepareStatement("INSERT INTO access.territorial_authorization(id,assignment_id,area_id,valid_from) VALUES (?,?,?,CURRENT_TIMESTAMP)")) {
                q.setObject(1, UUID.randomUUID()); q.setObject(2, wardenARole); q.setObject(3, areaB);
                assertSqlState("42501", q::executeUpdate);
            }
            connection.rollback();
        }
        execute("UPDATE access.territorial_authorization SET revoked_at = CURRENT_TIMESTAMP WHERE id = ?", authorization);
        assertThat(areasOf(wardenA)).isEmpty();
        try (var connection = runtime.getConnection()) {
            connection.setAutoCommit(false);
            identity(connection, wardenA);
            assertThat(count(connection, "SELECT count(*) FROM waters.fishing_area")).isZero();
            assertThat(count(connection, "SELECT count(*) FROM waters.area_jurisdiction")).isZero();
            connection.rollback();
        }
    }

    @Test
    void rowPoliciesRejectForeignScopeStaleMfaAndHistoryChanges() throws Exception {
        String insert = "INSERT INTO access.territorial_authorization(id,assignment_id,area_id,valid_from) VALUES (?,?,?,CURRENT_TIMESTAMP)";
        try (var connection = runtime.getConnection()) {
            connection.setAutoCommit(false);
            identity(connection, adminA, aContext, Instant.now());
            assertThat(count(connection, "SELECT count(*) FROM waters.fishing_area")).isEqualTo(1);
            assertThat(count(connection, "SELECT count(*) FROM waters.area_jurisdiction")).isEqualTo(1);
            // Another association's warden, another association's area, stale MFA and the system level are all rejected.
            for (UUID[] target : new UUID[][] {{wardenBRole, areaA}, {wardenARole, areaB}}) {
                connection.rollback();
                identity(connection, adminA, aContext, Instant.now());
                try (var q = connection.prepareStatement(insert)) {
                    q.setObject(1, UUID.randomUUID()); q.setObject(2, target[0]); q.setObject(3, target[1]);
                    assertSqlState("42501", q::executeUpdate);
                }
            }
            connection.rollback();
            identity(connection, adminA, aContext, Instant.now().minusSeconds(301));
            try (var q = connection.prepareStatement(insert)) {
                q.setObject(1, UUID.randomUUID()); q.setObject(2, wardenARole); q.setObject(3, areaA);
                assertSqlState("42501", q::executeUpdate);
            }
            connection.rollback();
            identity(connection, sys, sysContext, Instant.now());
            try (var q = connection.prepareStatement(insert)) {
                q.setObject(1, UUID.randomUUID()); q.setObject(2, wardenARole); q.setObject(3, areaA);
                assertSqlState("42501", q::executeUpdate);
            }
            connection.rollback();

            // The own scope is accepted; a revocation is final and nothing can be deleted or re-pointed.
            UUID id = UUID.randomUUID();
            identity(connection, adminA, aContext, Instant.now());
            try (var q = connection.prepareStatement(insert)) {
                q.setObject(1, id); q.setObject(2, wardenARole); q.setObject(3, areaA);
                assertThat(q.executeUpdate()).isEqualTo(1);
            }
            try (var q = connection.prepareStatement("UPDATE access.territorial_authorization SET revoked_at = CURRENT_TIMESTAMP WHERE id = ?")) {
                q.setObject(1, id); assertThat(q.executeUpdate()).isEqualTo(1);
            }
            try (var q = connection.prepareStatement("UPDATE access.territorial_authorization SET revoked_at = NULL WHERE id = ?")) {
                q.setObject(1, id); assertSqlState("42501", q::executeUpdate);
            }
            connection.rollback();
            for (String forbidden : List.of("DELETE FROM access.territorial_authorization",
                    "UPDATE access.territorial_authorization SET area_id = '" + areaB + "'",
                    "INSERT INTO waters.fishing_area(id,name) VALUES ('" + UUID.randomUUID() + "','Neovlašteno')",
                    "INSERT INTO waters.area_jurisdiction(id,area_id,organization_id,valid_from,basis) VALUES ('" + UUID.randomUUID() + "','" + areaB + "','" + a + "',CURRENT_TIMESTAMP + interval '1 year','Neovlašteno')",
                    "UPDATE waters.area_jurisdiction SET valid_until = CURRENT_TIMESTAMP WHERE id = '" + jurisdictionA + "'",
                    "UPDATE waters.fishing_area SET name = 'Preimenovano' WHERE id = '" + areaA + "'")) {
                identity(connection, adminA, aContext, Instant.now());
                try (var q = connection.createStatement()) {
                    // Missing privileges and policy checks raise an error; a row hidden from UPDATE is simply not changed.
                    try { assertThat(q.executeUpdate(forbidden)).as(forbidden).isZero(); }
                    catch (SQLException error) { assertThat(error.getSQLState()).as(forbidden).isEqualTo("42501"); }
                }
                connection.rollback();
            }
            assertThat(ownerCount("SELECT count(*) FROM waters.fishing_area WHERE id = '" + areaA + "' AND name = 'Područje A'")).isEqualTo(1);
            assertThat(ownerCount("SELECT count(*) FROM waters.area_jurisdiction WHERE id = '" + jurisdictionA + "' AND valid_until IS NULL")).isEqualTo(1);

            // The system administrator may shorten a jurisdiction, but not re-point, extend or reopen it.
            identity(connection, sys, sysContext, Instant.now());
            try (var q = connection.createStatement()) {
                assertSqlState("42501", () -> q.executeUpdate("UPDATE waters.area_jurisdiction SET organization_id = '" + b + "' WHERE id = '" + jurisdictionA + "'"));
            }
            connection.rollback();
            identity(connection, sys, sysContext, Instant.now());
            try (var q = connection.createStatement()) {
                assertThat(q.executeUpdate("UPDATE waters.area_jurisdiction SET valid_until = CURRENT_TIMESTAMP + interval '1 day' WHERE id = '" + jurisdictionA + "'")).isEqualTo(1);
                assertSqlState("42501", () -> q.executeUpdate("UPDATE waters.area_jurisdiction SET valid_until = CURRENT_TIMESTAMP + interval '2 days' WHERE id = '" + jurisdictionA + "'"));
            }
            connection.rollback();
            identity(connection, sys, sysContext, Instant.now().minusSeconds(301));
            try (var q = connection.createStatement()) {
                assertSqlState("42501", () -> q.executeUpdate("INSERT INTO waters.fishing_area(id,name) VALUES ('" + UUID.randomUUID() + "','Zastarjela prijava')"));
            }
            connection.rollback();
        }
    }

    @Test
    void databaseRejectsOverlapsNonWardensAndNonAssociations() throws Exception {
        String jurisdiction = "INSERT INTO waters.area_jurisdiction(id,area_id,organization_id,valid_from,basis) VALUES (?,?,?,CURRENT_TIMESTAMP,'Rješenje')";
        String authorization = "INSERT INTO access.territorial_authorization(id,assignment_id,area_id,valid_from) VALUES (?,?,?,CURRENT_TIMESTAMP)";
        assertSqlState("23P01", () -> execute(jurisdiction, UUID.randomUUID(), areaA, b));
        UUID unmanaged = area("Bez upravljača");
        assertSqlState("23514", () -> execute(jurisdiction, UUID.randomUUID(), unmanaged, federation));
        assertSqlState("23514", () -> execute(authorization, UUID.randomUUID(), operatorARole, areaA));
        assertSqlState("23503", () -> execute(authorization, UUID.randomUUID(), wardenARole, UUID.randomUUID()));
        UUID first = UUID.randomUUID();
        execute(authorization, first, wardenARole, areaA);
        assertSqlState("23P01", () -> execute(authorization, UUID.randomUUID(), wardenARole, areaA));
        execute("UPDATE access.territorial_authorization SET revoked_at = CURRENT_TIMESTAMP WHERE id = ?", first);
        execute(authorization, UUID.randomUUID(), wardenARole, areaA);
        assertSqlState("23503", () -> execute("DELETE FROM waters.fishing_area WHERE id = ?", areaA));
    }

    private List<AccessContextView.AreaView> areasOf(UUID user) {
        return contexts.available(ISSUER, user.toString()).stream().filter(context -> context.role() == Role.WARDEN)
                .findFirst().map(AccessContextView::areas).orElseThrow();
    }
    private void identity(Connection c, UUID user) throws SQLException {
        try (var q = c.prepareStatement("SELECT set_config('ribolov.issuer', ?, true), set_config('ribolov.subject', ?, true)")) {
            q.setString(1, ISSUER); q.setString(2, user.toString()); q.execute();
        }
    }
    private void identity(Connection c, UUID user, UUID context, Instant authTime) throws SQLException {
        try (var q = c.prepareStatement("SELECT set_config('ribolov.issuer', ?, true), set_config('ribolov.subject', ?, true),"
                + " set_config('ribolov.assignment_id', ?, true), set_config('ribolov.acr', '2', true), set_config('ribolov.auth_time', ?, true)")) {
            q.setString(1, ISSUER); q.setString(2, user.toString()); q.setString(3, context.toString()); q.setString(4, Long.toString(authTime.getEpochSecond())); q.execute();
        }
    }
    private AdminCaller caller(UUID id) { return new AdminCaller(ISSUER, id.toString(), "2", Instant.now()); }
    private UUID user(String name) throws SQLException {
        UUID id = UUID.randomUUID(); users.add(id);
        execute("INSERT INTO access.application_user(id,issuer,subject,display_name,active) VALUES (?,?,?,?,true)", id, ISSUER, id.toString(), name); return id;
    }
    private UUID organization(String name, String type) throws SQLException {
        UUID id = UUID.randomUUID(); organizations.add(id);
        execute("INSERT INTO organizations.organization(id,name,type,status) VALUES (?,?,?,'ACTIVE')", id, name, type); return id;
    }
    private UUID role(UUID user, UUID organization, String role) throws SQLException {
        UUID id = UUID.randomUUID();
        execute("INSERT INTO access.role_assignment(id,user_id,organization_id,role,valid_from) VALUES (?,?,?,?,CURRENT_TIMESTAMP - interval '1 hour')", id, user, organization, role); return id;
    }
    private UUID area(String name) throws SQLException {
        UUID id = UUID.randomUUID(); areas.add(id);
        execute("INSERT INTO waters.fishing_area(id,name) VALUES (?,?)", id, name); return id;
    }
    private UUID jurisdiction(UUID area, UUID organization) throws SQLException {
        UUID id = UUID.randomUUID();
        execute("INSERT INTO waters.area_jurisdiction(id,area_id,organization_id,valid_from,basis) VALUES (?,?,?,CURRENT_TIMESTAMP - interval '1 hour','Rješenje o nadležnosti')", id, area, organization); return id;
    }
    private void execute(String sql, Object... values) throws SQLException {
        try (var q = owner.prepareStatement(sql)) { for (int i = 0; i < values.length; i++) q.setObject(i + 1, values[i]); q.executeUpdate(); }
    }
    private int count(Connection c, String sql) throws SQLException {
        try (var q = c.createStatement(); var rows = q.executeQuery(sql)) { rows.next(); return rows.getInt(1); }
    }
    private int ownerCount(String sql) throws SQLException { return count(owner, sql); }
    private void assertSqlState(String state, SqlAction action) {
        assertThatThrownBy(action::run).isInstanceOf(SQLException.class).satisfies(e -> assertThat(((SQLException) e).getSQLState()).isEqualTo(state));
    }
    @FunctionalInterface private interface SqlAction { void run() throws SQLException; }
}
