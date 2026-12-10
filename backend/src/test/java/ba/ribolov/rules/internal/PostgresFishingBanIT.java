package ba.ribolov.rules.internal;

import ba.ribolov.access.api.OperationalAccess;
import ba.ribolov.access.api.Role;
import ba.ribolov.rules.api.FishingBans;
import ba.ribolov.rules.internal.application.FishingBanRegister;
import ba.ribolov.rules.internal.application.FishingBanRegister.BanState;
import ba.ribolov.rules.internal.application.FishingBanRegister.BanView;
import ba.ribolov.rules.internal.application.FishingBanRegister.Lift;
import ba.ribolov.rules.internal.application.FishingBanRegister.Publish;
import ba.ribolov.waters.model.FishingArea;
import jakarta.persistence.EntityManager;
import jakarta.persistence.EntityNotFoundException;
import java.sql.*;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.*;
import java.util.concurrent.*;
import javax.sql.DataSource;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.support.TransactionTemplate;
import static org.assertj.core.api.Assertions.*;

@SpringBootTest(properties = {
        "spring.datasource.url=${IT_DATABASE_URL}", "spring.datasource.username=${IT_DATABASE_USERNAME}",
        "spring.datasource.password=${IT_DATABASE_PASSWORD}", "spring.flyway.enabled=true",
        "spring.flyway.url=${IT_DATABASE_URL}", "spring.flyway.user=${IT_MIGRATION_USERNAME}",
        "spring.flyway.password=${IT_MIGRATION_PASSWORD}", "spring.jpa.hibernate.ddl-auto=validate",
        "ribolov.database.identity-context=true"
})
@ActiveProfiles("test")
class PostgresFishingBanIT {
    private static final String ISSUER = "https://identity.example.test";
    private static final ZoneId ZONE = ZoneId.of("Europe/Sarajevo");
    private static final LocalDate TODAY = LocalDate.now(ZONE);
    @Autowired FishingBanRegister register;
    @Autowired FishingBans bans;
    @Autowired OperationalAccess access;
    @Autowired EntityManager em;
    @Autowired TransactionTemplate transactions;
    @Autowired DataSource runtime;
    private Connection owner;
    private final List<UUID> users = new ArrayList<>(), organizations = new ArrayList<>(), areas = new ArrayList<>();
    private UUID adminA, operatorA, wardenA, adminB, sys, a, b;
    private UUID adminARole, operatorARole, wardenARole, adminBRole, sysRole;

    @BeforeEach
    void fixtures() throws Exception {
        owner = DriverManager.getConnection(System.getenv("IT_DATABASE_URL"), System.getenv("IT_MIGRATION_USERNAME"), System.getenv("IT_MIGRATION_PASSWORD"));
        adminA = user("Admin A"); operatorA = user("Operater A"); wardenA = user("Čuvar A"); adminB = user("Admin B"); sys = user("System");
        a = organization("A", "ASSOCIATION"); b = organization("B", "ASSOCIATION");
        adminARole = role(adminA, a, "ASSOCIATION_ADMIN");
        operatorARole = role(operatorA, a, "OPERATOR");
        wardenARole = role(wardenA, a, "WARDEN");
        adminBRole = role(adminB, b, "ASSOCIATION_ADMIN");
        sysRole = role(sys, null, "SYSTEM_ADMIN");
    }
    @AfterEach
    void cleanup() throws Exception {
        if (owner == null) return;
        try {
            for (UUID organization : organizations) execute("DELETE FROM rules.fishing_ban WHERE organization_id = ?", organization);
            for (UUID area : areas) {
                execute("DELETE FROM waters.area_jurisdiction WHERE area_id = ?", area);
                execute("DELETE FROM waters.fishing_area WHERE id = ?", area);
            }
            for (UUID id : users) execute("DELETE FROM access.role_assignment WHERE user_id = ?", id);
            for (UUID id : organizations) execute("DELETE FROM organizations.organization WHERE id = ?", id);
            for (UUID id : users) execute("DELETE FROM access.application_user WHERE id = ?", id);
        } finally {
            owner.close();
        }
    }

    @Test
    void administratorKeepsBansWithRuntimeAccountAndAssociationsAreIsolated() throws Exception {
        UUID vrbas = area("Vrbas", a, TODAY.minusYears(1), TODAY.plusDays(30));
        jurisdiction(vrbas, b, TODAY.plusDays(30), null);
        UUID sana = area("Sana", b, TODAY.minusYears(1), null);

        assertThat(register.areas(caller(adminA), adminARole)).extracting(FishingBanRegister.BanArea::name).containsExactly("Vrbas");
        var pollution = register.publish(caller(adminA), adminARole, new Publish(vrbas, null, null, "Zagađenje"));
        assertThat(pollution.state()).isEqualTo(BanState.ACTIVE);
        assertThat(pollution.createdBy()).isEqualTo("Admin A");
        assertThat(pollution.effectiveUntil()).isEqualTo(midnight(TODAY.plusDays(30)));
        assertThat(pollution.endsWithJurisdiction()).isTrue();
        var spawning = register.publish(caller(adminA), adminARole, new Publish(vrbas, TODAY.plusDays(3), TODAY.plusDays(4), "Mrijest"));
        // B publishes for the time it manages the Vrbas.
        var later = register.publish(caller(adminB), adminBRole, new Publish(vrbas, TODAY.plusDays(40), null, "Mrijest"));
        assertThat(later.state()).isEqualTo(BanState.SCHEDULED);
        register.publish(caller(adminB), adminBRole, new Publish(sana, null, null, "Zagađenje"));

        // Operators read the bans of their association; each association sees only its own.
        assertThat(register.list(caller(operatorA), operatorARole)).extracting(BanView::id).containsExactly(pollution.id(), spawning.id());
        assertThat(register.list(caller(adminB), adminBRole)).hasSize(2).extracting(BanView::id).doesNotContain(pollution.id(), spawning.id());
        assertThatThrownBy(() -> register.publish(caller(operatorA), operatorARole, new Publish(vrbas, null, null, "X")))
                .isInstanceOf(AccessDeniedException.class);
        assertThatThrownBy(() -> register.publish(caller(adminA), adminARole, new Publish(sana, null, null, "X")))
                .isInstanceOf(EntityNotFoundException.class);
        assertThatThrownBy(() -> register.lift(caller(adminB), adminBRole, pollution.id(), new Lift(pollution.version(), "X")))
                .isInstanceOf(EntityNotFoundException.class);

        // The sale check runs in the operator's transaction and sees the bans in effect in the association's areas.
        var blocking = transactions.execute(status -> {
            access.require(caller(operatorA), operatorARole, Set.of(Role.OPERATOR));
            return bans.blocking(List.of(em.find(FishingArea.class, vrbas)), midnight(TODAY.plusDays(3)), midnight(TODAY.plusDays(4)));
        });
        assertThat(blocking).extracting(FishingBans.Blocking::id).containsExactlyInAnyOrder(pollution.id(), spawning.id());

        var withdrawn = register.lift(caller(adminA), adminARole, spawning.id(), new Lift(spawning.version(), "Pogrešan datum"));
        assertThat(withdrawn.state()).isEqualTo(BanState.WITHDRAWN);
        var lifted = register.lift(caller(adminA), adminARole, pollution.id(), new Lift(pollution.version(), "Sanirano"));
        assertThat(lifted.state()).isEqualTo(BanState.LIFTED);
        assertThat(lifted.liftedBy()).isEqualTo("Admin A");
        List<FishingBans.Blocking> afterLifting = transactions.execute(status -> {
            access.require(caller(operatorA), operatorARole, Set.of(Role.OPERATOR));
            return bans.blocking(List.of(em.find(FishingArea.class, vrbas)), midnight(TODAY.plusDays(1)), null);
        });
        assertThat(afterLifting).isEmpty();
        assertThat(count(owner, "SELECT count(*) FROM rules.fishing_ban WHERE id = '" + pollution.id() + "' AND lifted_by_id = '" + adminARole
                + "' AND lift_reason = 'Sanirano' AND ends_at IS NULL")).isEqualTo(1);
    }

    @Test
    void concurrentLiftingIsDecidedOnce() throws Exception {
        UUID vrbas = area("Vrbas", a, TODAY.minusYears(1), null);
        for (int round = 0; round < 3; round++) {
            var ban = register.publish(caller(adminA), adminARole, new Publish(vrbas, null, null, "Zagađenje " + round));
            var start = new CountDownLatch(1);
            var pool = Executors.newFixedThreadPool(2);
            try {
                var first = pool.submit(attempt(start, () -> register.lift(caller(adminA), adminARole, ban.id(), new Lift(ban.version(), "Prvi"))));
                var second = pool.submit(attempt(start, () -> register.lift(caller(adminA), adminARole, ban.id(), new Lift(ban.version(), "Drugi"))));
                start.countDown();
                assertThat(List.of(first.get(30, TimeUnit.SECONDS), second.get(30, TimeUnit.SECONDS))).containsExactlyInAnyOrder(true, false);
            } finally {
                pool.shutdownNow();
            }
            assertThat(count(owner, "SELECT count(*) FROM rules.fishing_ban WHERE id = '" + ban.id() + "' AND lifted_at IS NOT NULL")).isEqualTo(1);
        }
    }

    @Test
    void rowPoliciesIsolateBansAndAllowOnlyLifting() throws Exception {
        UUID vrbas = area("Vrbas", a, TODAY.minusYears(1), null);
        UUID sana = area("Sana", b, TODAY.minusYears(1), null);
        UUID own = register.publish(caller(adminA), adminARole, new Publish(vrbas, null, null, "Zagađenje")).id();
        UUID foreign = register.publish(caller(adminB), adminBRole, new Publish(sana, null, null, "Zagađenje")).id();
        String insert = "INSERT INTO rules.fishing_ban(id,area_id,organization_id,starts_at,reason,created_by_id,created_at)"
                + " VALUES ('" + UUID.randomUUID() + "','%s','%s',%s,'Mrijest','%s',CURRENT_TIMESTAMP)";
        String lift = "UPDATE rules.fishing_ban SET lifted_at = CURRENT_TIMESTAMP, lifted_by_id = '%s', lift_reason = 'Sanirano' WHERE id = '%s'";

        try (var connection = runtime.getConnection()) {
            connection.setAutoCommit(false);
            // No identity, a warden, the administrative context and the system level see no bans.
            assertThat(count(connection, "SELECT count(*) FROM rules.fishing_ban")).isZero();
            connection.rollback();
            operational(connection, wardenA, wardenARole);
            assertThat(count(connection, "SELECT count(*) FROM rules.fishing_ban")).isZero();
            connection.rollback();
            administrative(connection, adminA, adminARole);
            assertThat(count(connection, "SELECT count(*) FROM rules.fishing_ban")).isZero();
            connection.rollback();
            administrative(connection, sys, sysRole);
            assertThat(count(connection, "SELECT count(*) FROM rules.fishing_ban")).isZero();
            connection.rollback();

            // An operator reads the bans of A and changes nothing.
            operational(connection, operatorA, operatorARole);
            assertThat(count(connection, "SELECT count(*) FROM rules.fishing_ban")).isEqualTo(1);
            assertThat(count(connection, "SELECT count(*) FROM rules.fishing_ban WHERE id = '" + foreign + "'")).isZero();
            connection.rollback();
            operational(connection, operatorA, operatorARole);
            try (var q = connection.createStatement()) {
                // Row checks run before the row policies, so either of them may be the one that refuses.
                assertThatThrownBy(() -> q.executeUpdate(insert.formatted(vrbas, a, "CURRENT_TIMESTAMP", operatorARole))).isInstanceOf(SQLException.class)
                        .satisfies(e -> assertThat(((SQLException) e).getSQLState()).isIn("42501", "23514"));
            }
            connection.rollback();
            operational(connection, operatorA, operatorARole);
            try (var q = connection.createStatement()) { assertThat(q.executeUpdate(lift.formatted(operatorARole, own))).isZero(); }
            connection.rollback();
            operational(connection, operatorA, operatorARole);
            try (var q = connection.createStatement()) { assertSqlState("42501", () -> q.executeUpdate("DELETE FROM rules.fishing_ban")); }
            connection.rollback();

            // The administrator: no other change than lifting, never in another's name, nothing of B.
            for (String forbidden : List.of("UPDATE rules.fishing_ban SET reason = 'Izmjena' WHERE id = '" + own + "'",
                    "UPDATE rules.fishing_ban SET ends_at = CURRENT_TIMESTAMP + interval '1 day' WHERE id = '" + own + "'",
                    "DELETE FROM rules.fishing_ban WHERE id = '" + own + "'",
                    lift.formatted(adminBRole, own), lift.formatted(operatorARole, own),
                    insert.formatted(sana, a, "CURRENT_TIMESTAMP", adminARole),
                    insert.formatted(vrbas, a, "CURRENT_TIMESTAMP - interval '1 day'", adminARole),
                    insert.formatted(vrbas, b, "CURRENT_TIMESTAMP", adminBRole))) {
                operational(connection, adminA, adminARole);
                try (var q = connection.createStatement()) {
                    assertThatThrownBy(() -> q.executeUpdate(forbidden)).as(forbidden).isInstanceOf(SQLException.class)
                            .satisfies(e -> assertThat(((SQLException) e).getSQLState()).isIn("42501", "23514"));
                }
                connection.rollback();
            }
            operational(connection, adminA, adminARole);
            try (var q = connection.createStatement()) {
                assertThat(q.executeUpdate(lift.formatted(adminARole, foreign))).isZero();
                assertThat(q.executeUpdate(insert.formatted(vrbas, a, "CURRENT_TIMESTAMP + interval '2 days'", adminARole))).isEqualTo(1);
                assertThat(q.executeUpdate(lift.formatted(adminARole, own))).isEqualTo(1);
                assertSqlState("42501", () -> q.executeUpdate(lift.formatted(adminARole, own)));
            }
            connection.rollback();
        }
        assertThat(count(owner, "SELECT count(*) FROM rules.fishing_ban WHERE lifted_at IS NULL AND id IN ('" + own + "','" + foreign + "')")).isEqualTo(2);
    }

    @Test
    void databaseRejectsInvalidBans() throws Exception {
        UUID vrbas = area("Vrbas", a, TODAY.minusYears(1), null);
        UUID later = area("Pliva", a, TODAY.plusDays(10), null);
        UUID federation = organization("Savez", "FEDERATION");
        String insert = "INSERT INTO rules.fishing_ban(id,area_id,organization_id,starts_at,ends_at,reason,created_by_id,created_at)"
                + " VALUES (?,?,?,CURRENT_TIMESTAMP + ?::interval,CURRENT_TIMESTAMP + ?::interval,?,?,CURRENT_TIMESTAMP)";
        // Published by the administrator of the association that manages the area when the ban starts, never backdated.
        assertSqlState("23514", () -> execute(insert, UUID.randomUUID(), vrbas, a, "0", null, "Mrijest", operatorARole));
        assertSqlState("23514", () -> execute(insert, UUID.randomUUID(), vrbas, a, "0", null, "Mrijest", adminBRole));
        assertSqlState("23514", () -> execute(insert, UUID.randomUUID(), vrbas, federation, "0", null, "Mrijest", adminARole));
        assertSqlState("23514", () -> execute(insert, UUID.randomUUID(), later, a, "0", null, "Mrijest", adminARole));
        assertSqlState("23514", () -> execute(insert, UUID.randomUUID(), vrbas, a, "-1 day", null, "Mrijest", adminARole));
        assertSqlState("23514", () -> execute(insert, UUID.randomUUID(), vrbas, a, "1 day", "1 day", "Mrijest", adminARole));
        assertSqlState("23514", () -> execute(insert, UUID.randomUUID(), vrbas, a, "0", null, " ", adminARole));
        assertSqlState("23514", () -> execute("INSERT INTO rules.fishing_ban(id,area_id,organization_id,starts_at,reason,created_by_id,created_at,"
                + "lifted_at,lifted_by_id,lift_reason) VALUES (?,?,?,CURRENT_TIMESTAMP,'Mrijest',?,CURRENT_TIMESTAMP,CURRENT_TIMESTAMP,?,'X')",
                UUID.randomUUID(), vrbas, a, adminARole, adminARole));
        execute(insert, UUID.randomUUID(), later, a, "10 days", null, "Mrijest", adminARole);
        UUID id = UUID.randomUUID();
        execute(insert, id, vrbas, a, "0", "30 seconds", "Zagađenje", adminARole);

        // Even the migration account changes a ban only by lifting it once, completely, before its end, as an administrator.
        assertSqlState("42501", () -> execute("UPDATE rules.fishing_ban SET reason = 'Izmjena' WHERE id = ?", id));
        assertSqlState("42501", () -> execute("UPDATE rules.fishing_ban SET lifted_at = CURRENT_TIMESTAMP WHERE id = ?", id));
        assertSqlState("42501", () -> execute("UPDATE rules.fishing_ban SET lifted_at = CURRENT_TIMESTAMP, lifted_by_id = ?, lift_reason = 'X' WHERE id = ?", operatorARole, id));
        assertSqlState("42501", () -> execute("UPDATE rules.fishing_ban SET lifted_at = CURRENT_TIMESTAMP + interval '40 seconds', lifted_by_id = ?,"
                + " lift_reason = 'X' WHERE id = ?", adminARole, id));
        assertSqlState("23514", () -> execute("UPDATE rules.fishing_ban SET lifted_at = CURRENT_TIMESTAMP, lifted_by_id = ?, lift_reason = ' ' WHERE id = ?", adminARole, id));
        execute("UPDATE rules.fishing_ban SET lifted_at = CURRENT_TIMESTAMP, lifted_by_id = ?, lift_reason = 'Sanirano' WHERE id = ?", adminARole, id);
        assertSqlState("42501", () -> execute("UPDATE rules.fishing_ban SET lifted_at = CURRENT_TIMESTAMP, lifted_by_id = ?, lift_reason = 'Opet' WHERE id = ?", adminARole, id));
        assertSqlState("23503", () -> execute("DELETE FROM waters.fishing_area WHERE id = ?", vrbas));
    }

    private static Instant midnight(LocalDate day) { return day.atStartOfDay(ZONE).toInstant(); }
    private Callable<Boolean> attempt(CountDownLatch start, Callable<?> action) {
        return () -> {
            start.await();
            try { action.call(); return true; }
            catch (IllegalStateException | jakarta.persistence.OptimisticLockException
                   | org.springframework.orm.ObjectOptimisticLockingFailureException refused) { return false; }
        };
    }
    private UUID area(String name, UUID organization, LocalDate from, LocalDate until) throws SQLException {
        UUID id = UUID.randomUUID(); areas.add(id);
        execute("INSERT INTO waters.fishing_area(id,name) VALUES (?,?)", id, name);
        jurisdiction(id, organization, from, until);
        return id;
    }
    private void jurisdiction(UUID area, UUID organization, LocalDate from, LocalDate until) throws SQLException {
        execute("INSERT INTO waters.area_jurisdiction(id,area_id,organization_id,valid_from,valid_until,basis) VALUES (?,?,?,?,?,'Rješenje 1/2026')",
                UUID.randomUUID(), area, organization, Timestamp.from(midnight(from)), until == null ? null : Timestamp.from(midnight(until)));
    }
    private OperationalAccess.Caller caller(UUID id) { return new OperationalAccess.Caller(ISSUER, id.toString()); }
    private void operational(Connection c, UUID user, UUID assignment) throws SQLException {
        try (var q = c.prepareStatement("SELECT set_config('ribolov.issuer', ?, true), set_config('ribolov.subject', ?, true),"
                + " set_config('ribolov.operation_assignment_id', ?, true)")) {
            q.setString(1, ISSUER); q.setString(2, user.toString()); q.setString(3, assignment.toString()); q.execute();
        }
    }
    private void administrative(Connection c, UUID user, UUID assignment) throws SQLException {
        try (var q = c.prepareStatement("SELECT set_config('ribolov.issuer', ?, true), set_config('ribolov.subject', ?, true),"
                + " set_config('ribolov.assignment_id', ?, true), set_config('ribolov.auth_time', ?, true)")) {
            q.setString(1, ISSUER); q.setString(2, user.toString()); q.setString(3, assignment.toString()); q.setString(4, Long.toString(Instant.now().getEpochSecond())); q.execute();
        }
    }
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
    private void execute(String sql, Object... values) throws SQLException {
        try (var q = owner.prepareStatement(sql)) {
            for (int i = 0; i < values.length; i++) {
                if (values[i] == null) q.setNull(i + 1, Types.OTHER); else q.setObject(i + 1, values[i]);
            }
            q.executeUpdate();
        }
    }
    private int count(Connection c, String sql) throws SQLException {
        try (var q = c.createStatement(); var rows = q.executeQuery(sql)) { rows.next(); return rows.getInt(1); }
    }
    private void assertSqlState(String state, SqlAction action) {
        assertThatThrownBy(action::run).isInstanceOf(SQLException.class).satisfies(e -> assertThat(((SQLException) e).getSQLState()).isEqualTo(state));
    }
    @FunctionalInterface private interface SqlAction { void run() throws SQLException; }
}
