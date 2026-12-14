package ba.ribolov.permits.internal;

import ba.ribolov.access.api.OperationalAccess;
import ba.ribolov.permits.internal.application.PermitCatalog;
import ba.ribolov.permits.internal.application.PermitCatalog.Confirm;
import ba.ribolov.permits.internal.application.PermitCatalog.Draft;
import ba.ribolov.permits.internal.application.PermitCatalog.ProductState;
import ba.ribolov.permits.internal.application.PermitCatalog.VersionState;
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
import static ba.ribolov.permits.internal.domain.ProductVersion.Duration.*;
import static ba.ribolov.permits.internal.domain.ProductVersion.Purpose.*;
import static org.assertj.core.api.Assertions.*;

@SpringBootTest(properties = {
        "spring.datasource.url=${IT_DATABASE_URL}", "spring.datasource.username=${IT_DATABASE_USERNAME}",
        "spring.datasource.password=${IT_DATABASE_PASSWORD}", "spring.flyway.enabled=true",
        "spring.flyway.url=${IT_DATABASE_URL}", "spring.flyway.user=${IT_MIGRATION_USERNAME}",
        "spring.flyway.password=${IT_MIGRATION_PASSWORD}", "spring.jpa.hibernate.ddl-auto=validate",
        "ribolov.database.identity-context=true"
})
@ActiveProfiles("test")
class PostgresPermitCatalogIT {
    private static final String ISSUER = "https://identity.example.test";
    private static final ZoneId ZONE = ZoneId.of("Europe/Sarajevo");
    private static final LocalDate TODAY = LocalDate.now(ZONE);
    private static final List<String> TABLES = List.of("permits.permit_product", "permits.product_version", "permits.product_version_area");
    @Autowired PermitCatalog catalog;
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
            for (UUID organization : organizations) {
                execute("DELETE FROM permits.product_version_area WHERE version_id IN (SELECT v.id FROM permits.product_version v"
                        + " JOIN permits.permit_product p ON p.id = v.product_id WHERE p.organization_id = ?)", organization);
                execute("DELETE FROM permits.product_version WHERE product_id IN (SELECT id FROM permits.permit_product WHERE organization_id = ?)", organization);
                execute("DELETE FROM permits.permit_product WHERE organization_id = ?", organization);
            }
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
    void administratorKeepsTheCatalogWithRuntimeAccountAndAssociationsAreIsolated() throws Exception {
        UUID vrbas = area("Vrbas", a, TODAY.minusYears(1), null);
        UUID ending = area("Pliva", a, TODAY.minusYears(1), TODAY.plusDays(20));
        UUID sana = area("Sana", b, TODAY.minusYears(1), null);

        assertThat(catalog.areas(caller(adminA), adminARole)).extracting(PermitCatalog.CoverageArea::name).containsExactly("Pliva", "Vrbas");
        var created = catalog.create(caller(adminA), adminARole, new Draft(null, "Sedmodnevna", STANDARD, true, "15.5", null,
                DATE_RANGE, 7, TODAY, null, "Ribolov s obale.", List.of(vrbas, ending)));
        UUID product = created.id();
        assertThat(created.createdBy()).isEqualTo("Admin A");
        // The jurisdiction over Pliva ends before the offer does, so the catalog refuses to publish it.
        assertThatThrownBy(() -> catalog.publish(caller(adminA), adminARole, product, new Confirm(created.versions().get(0).version())))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("Pliva");
        var saved = catalog.saveDraft(caller(adminA), adminARole, product, new Draft(created.versions().get(0).version(), "Sedmodnevna", STANDARD, true,
                "15.5", null, DATE_RANGE, 7, TODAY, TODAY.plusDays(20), "Ribolov s obale.", List.of(vrbas, ending)));
        var published = catalog.publish(caller(adminA), adminARole, product, new Confirm(saved.versions().get(0).version()));
        assertThat(published.state()).isEqualTo(ProductState.OFFERED);
        assertThat(published.versions().get(0).publishedBy()).isEqualTo("Admin A");
        assertThat(published.versions().get(0).areas()).hasSize(2);

        // Operators read what is published; the next draft stays with the administrator.
        var next = catalog.newDraft(caller(adminA), adminARole, product);
        assertThat(next.versions()).extracting(PermitCatalog.VersionView::state).containsExactly(VersionState.CURRENT, VersionState.DRAFT);
        assertThat(catalog.list(caller(operatorA), operatorARole)).singleElement()
                .satisfies(view -> assertThat(view.versions()).extracting(PermitCatalog.VersionView::state).containsExactly(VersionState.CURRENT));
        assertThatThrownBy(() -> catalog.areas(caller(operatorA), operatorARole)).isInstanceOf(AccessDeniedException.class);

        // Another association neither sees the product nor uses its areas.
        assertThat(catalog.list(caller(adminB), adminBRole)).isEmpty();
        assertThatThrownBy(() -> catalog.get(caller(adminB), adminBRole, product)).isInstanceOf(EntityNotFoundException.class);
        assertThatThrownBy(() -> catalog.create(caller(adminB), adminBRole, new Draft(null, "Dnevna", STANDARD, false, "10", null, DAY, null,
                TODAY, null, null, List.of(vrbas)))).isInstanceOf(EntityNotFoundException.class);
        var foreign = catalog.create(caller(adminB), adminBRole, new Draft(null, "Dnevna", TOURIST, false, "10", null, DAY, null, TODAY, null, null, List.of(sana)));
        assertThat(catalog.publish(caller(adminB), adminBRole, foreign.id(), new Confirm(foreign.versions().get(0).version())).state())
                .isEqualTo(ProductState.OFFERED);

        var retired = catalog.retire(caller(adminA), adminARole, product, new Confirm(next.version()));
        assertThat(retired.state()).isEqualTo(ProductState.RETIRED);
        assertThat(retired.retiredBy()).isEqualTo("Admin A");
        assertThatThrownBy(() -> catalog.saveDraft(caller(adminA), adminARole, product, new Draft(next.versions().get(1).version(), "Sedmodnevna",
                STANDARD, true, "20", null, DATE_RANGE, 7, TODAY.plusDays(1), null, null, List.of(vrbas)))).isInstanceOf(IllegalStateException.class);
        assertThat(count(owner, "SELECT count(*) FROM permits.product_version WHERE product_id = '" + product + "'")).isEqualTo(2);
        assertThat(count(owner, "SELECT count(*) FROM permits.product_version_area a JOIN permits.product_version v ON v.id = a.version_id"
                + " WHERE v.product_id = '" + product + "' AND v.published_at IS NOT NULL")).isEqualTo(2);
    }

    @Test
    void concurrentPublicationAndRetirementAreDecidedOneAfterTheOther() throws Exception {
        UUID vrbas = area("Vrbas", a, TODAY.minusYears(1), null);
        for (int round = 0; round < 3; round++) {
            var created = catalog.create(caller(adminA), adminARole, new Draft(null, "Dnevna " + round, STANDARD, false, "10", null, DAY, null,
                    TODAY, null, null, List.of(vrbas)));
            long draft = created.versions().get(0).version();
            long product = created.version();
            var start = new CountDownLatch(1);
            var pool = Executors.newFixedThreadPool(2);
            try {
                var publish = pool.submit(attempt(start, () -> catalog.publish(caller(adminA), adminARole, created.id(), new Confirm(draft))));
                var retire = pool.submit(attempt(start, () -> catalog.retire(caller(adminA), adminARole, created.id(), new Confirm(product))));
                start.countDown();
                // Publishing does not change the product, so retiring always succeeds; publishing succeeds only if it came first.
                boolean publishedFirst = publish.get(30, TimeUnit.SECONDS);
                assertThat(retire.get(30, TimeUnit.SECONDS)).isTrue();
                assertThat(count(owner, "SELECT count(*) FROM permits.product_version WHERE product_id = '" + created.id() + "' AND published_at IS NOT NULL"))
                        .isEqualTo(publishedFirst ? 1 : 0);
            } finally {
                pool.shutdownNow();
            }
            // Whichever came first, a retired product never gets a version published after its retirement.
            assertThat(count(owner, "SELECT count(*) FROM permits.product_version v JOIN permits.permit_product p ON p.id = v.product_id"
                    + " WHERE p.id = '" + created.id() + "' AND v.published_at > p.retired_at")).isZero();
        }
    }

    @Test
    void rowPoliciesIsolateTheCatalogAndProtectPublishedVersions() throws Exception {
        UUID vrbas = area("Vrbas", a, TODAY.minusYears(1), null);
        UUID later = area("Pliva", a, TODAY.plusDays(10), null);
        UUID sana = area("Sana", b, TODAY.minusYears(1), null);
        var offered = catalog.create(caller(adminA), adminARole, new Draft(null, "Godišnja", STANDARD, true, "100", null, CALENDAR_YEAR, null,
                TODAY, null, null, List.of(vrbas)));
        UUID product = offered.id();
        UUID published = offered.versions().get(0).id();
        catalog.publish(caller(adminA), adminARole, product, new Confirm(offered.versions().get(0).version()));
        UUID draft = catalog.newDraft(caller(adminA), adminARole, product).versions().get(1).id();
        var foreign = catalog.create(caller(adminB), adminBRole, new Draft(null, "Dnevna", STANDARD, false, "10", null, DAY, null, TODAY, null, null, List.of(sana)));
        UUID foreignDraft = foreign.versions().get(0).id();

        try (var connection = runtime.getConnection()) {
            connection.setAutoCommit(false);
            // No identity, a warden, the administrative context and the system level see nothing of the catalog.
            for (String table : TABLES) assertThat(count(connection, "SELECT count(*) FROM " + table)).as(table).isZero();
            connection.rollback();
            operational(connection, wardenA, wardenARole);
            for (String table : TABLES) assertThat(count(connection, "SELECT count(*) FROM " + table)).as(table).isZero();
            connection.rollback();
            administrative(connection, adminA, adminARole);
            for (String table : TABLES) assertThat(count(connection, "SELECT count(*) FROM " + table)).as(table).isZero();
            connection.rollback();
            administrative(connection, sys, sysRole);
            for (String table : TABLES) assertThat(count(connection, "SELECT count(*) FROM " + table)).as(table).isZero();
            connection.rollback();

            // An operator reads the product and its published version with its coverage, not the draft, and nothing of B.
            operational(connection, operatorA, operatorARole);
            assertThat(count(connection, "SELECT count(*) FROM permits.permit_product")).isEqualTo(1);
            assertThat(count(connection, "SELECT count(*) FROM permits.product_version")).isEqualTo(1);
            assertThat(count(connection, "SELECT count(*) FROM permits.product_version_area")).isEqualTo(1);
            assertThat(count(connection, "SELECT count(*) FROM permits.product_version_area WHERE version_id = '" + draft + "'")).isZero();
            // Staff read the areas their association manages and the periods of that jurisdiction, not those of B.
            assertThat(count(connection, "SELECT count(*) FROM waters.fishing_area")).isEqualTo(2);
            assertThat(count(connection, "SELECT count(*) FROM waters.area_jurisdiction")).isEqualTo(2);
            connection.rollback();
            operational(connection, adminA, adminARole);
            assertThat(count(connection, "SELECT count(*) FROM permits.product_version")).isEqualTo(2);
            assertThat(count(connection, "SELECT count(*) FROM permits.product_version_area")).isEqualTo(2);
            assertThat(count(connection, "SELECT count(*) FROM permits.product_version WHERE id = '" + foreignDraft + "'")).isZero();
            connection.rollback();

            String version = "INSERT INTO permits.product_version(id,product_id,name,purpose,membership_required,price,duration,valid_from,"
                    + "created_by_id,created_at) VALUES ('" + UUID.randomUUID() + "','" + product + "','Nova','STANDARD',false,5,'DAY','" + TODAY + "','%s',CURRENT_TIMESTAMP)";
            String publish = "UPDATE permits.product_version SET published_at = CURRENT_TIMESTAMP, published_by_id = '%s' WHERE id = '%s'";
            String retire = "UPDATE permits.permit_product SET retired_at = CURRENT_TIMESTAMP, retired_by_id = '%s' WHERE id = '" + product + "'";
            // An operator changes nothing in the catalog.
            for (String forbidden : List.of(version.formatted(operatorARole),
                    "INSERT INTO permits.permit_product(id,organization_id,created_by_id,created_at) VALUES ('" + UUID.randomUUID() + "','" + a + "','"
                            + operatorARole + "',CURRENT_TIMESTAMP)",
                    "INSERT INTO permits.product_version_area(version_id,area_id) VALUES ('" + draft + "','" + later + "')")) {
                operational(connection, operatorA, operatorARole);
                // Row checks run before the row policies, so either of them may be the one that refuses.
                try (var q = connection.createStatement()) {
                    assertThatThrownBy(() -> q.executeUpdate(forbidden)).as(forbidden).isInstanceOf(SQLException.class)
                            .satisfies(e -> assertThat(((SQLException) e).getSQLState()).isIn("42501", "23514"));
                }
                connection.rollback();
            }
            operational(connection, operatorA, operatorARole);
            try (var q = connection.createStatement()) {
                assertThat(q.executeUpdate("UPDATE permits.product_version SET name = 'X'")).isZero();
                assertThat(q.executeUpdate("DELETE FROM permits.product_version_area")).isZero();
                assertThat(q.executeUpdate(publish.formatted(operatorARole, draft))).isZero();
                assertThat(q.executeUpdate(retire.formatted(operatorARole))).isZero();
            }
            connection.rollback();

            // The administrator: nothing published changes, no version is deleted, the issuer and author stay.
            for (String forbidden : List.of("UPDATE permits.product_version SET price = 1 WHERE id = '" + published + "'",
                    "UPDATE permits.product_version SET published_at = NULL, published_by_id = NULL WHERE id = '" + published + "'",
                    "DELETE FROM permits.product_version_area WHERE version_id = '" + published + "'",
                    "INSERT INTO permits.product_version_area(version_id,area_id) VALUES ('" + published + "','" + later + "')",
                    "UPDATE permits.product_version SET created_by_id = '" + operatorARole + "' WHERE id = '" + draft + "'",
                    "UPDATE permits.permit_product SET organization_id = '" + b + "'",
                    "DELETE FROM permits.product_version WHERE id = '" + draft + "'",
                    "DELETE FROM permits.permit_product",
                    // Publishing and retiring happen in the acting administrator's own name.
                    publish.formatted(adminBRole, draft), retire.formatted(adminBRole))) {
                operational(connection, adminA, adminARole);
                try (var q = connection.createStatement()) {
                    assertThatThrownBy(() -> q.executeUpdate(forbidden)).as(forbidden).isInstanceOf(SQLException.class)
                            .satisfies(e -> assertThat(((SQLException) e).getSQLState()).isIn("42501", "23514"));
                }
                connection.rollback();
            }
            // A draft that starts on the same day as a published version is refused by the database as well.
            operational(connection, adminA, adminARole);
            try (var q = connection.createStatement()) {
                assertSqlState("23505", () -> q.execute("UPDATE permits.product_version SET valid_from = '" + TODAY + "' WHERE id = '" + draft + "';"
                        + publish.formatted(adminARole, draft)));
            }
            connection.rollback();
            // Coverage that the issuer does not manage for the whole offer, an offer in the past, a draft without areas.
            for (String invalid : List.of(
                    "INSERT INTO permits.product_version_area(version_id,area_id) VALUES ('" + draft + "','" + sana + "')",
                    "UPDATE permits.product_version SET valid_from = '" + TODAY.plusDays(1) + "' WHERE id = '" + draft + "';"
                            + "INSERT INTO permits.product_version_area(version_id,area_id) VALUES ('" + draft + "','" + later + "');"
                            + publish.formatted(adminARole, draft),
                    "UPDATE permits.product_version SET valid_from = '" + TODAY.minusDays(1) + "' WHERE id = '" + draft + "';" + publish.formatted(adminARole, draft),
                    "UPDATE permits.product_version SET valid_from = '" + TODAY.plusDays(1) + "' WHERE id = '" + draft + "';"
                            + "DELETE FROM permits.product_version_area WHERE version_id = '" + draft + "';" + publish.formatted(adminARole, draft))) {
                operational(connection, adminA, adminARole);
                try (var q = connection.createStatement()) { assertSqlState("23514", () -> q.execute(invalid)); }
                connection.rollback();
            }
            // A draft from the next day with an area managed from the first day publishes, and then stays as it is.
            operational(connection, adminA, adminARole);
            try (var q = connection.createStatement()) {
                assertThat(q.executeUpdate("UPDATE permits.product_version SET valid_from = '" + TODAY.plusDays(10) + "', price = 0,"
                        + " exemption_basis = 'Odluka skupštine' WHERE id = '" + draft + "'")).isEqualTo(1);
                assertThat(q.executeUpdate("INSERT INTO permits.product_version_area(version_id,area_id) VALUES ('" + draft + "','" + later + "')")).isEqualTo(1);
                assertThat(q.executeUpdate(publish.formatted(adminARole, draft))).isEqualTo(1);
                assertSqlState("42501", () -> q.executeUpdate("UPDATE permits.product_version SET terms = 'Izmjena' WHERE id = '" + draft + "'"));
            }
            connection.rollback();
            // Retiring is final and blocks new versions.
            operational(connection, adminA, adminARole);
            try (var q = connection.createStatement()) {
                assertThat(q.executeUpdate(retire.formatted(adminARole))).isEqualTo(1);
                assertSqlState("42501", () -> q.executeUpdate("UPDATE permits.permit_product SET retired_at = NULL, retired_by_id = NULL WHERE id = '" + product + "'"));
            }
            connection.rollback();
            operational(connection, adminA, adminARole);
            try (var q = connection.createStatement()) {
                assertThat(q.executeUpdate(retire.formatted(adminARole))).isEqualTo(1);
                assertSqlState("42501", () -> q.executeUpdate("UPDATE permits.product_version SET name = 'Izmjena' WHERE id = '" + draft + "'"));
            }
            connection.rollback();
            // Nothing of B is visible or changeable.
            operational(connection, adminA, adminARole);
            try (var q = connection.createStatement()) {
                assertThat(q.executeUpdate("UPDATE permits.product_version SET name = 'Tuđa' WHERE id = '" + foreignDraft + "'")).isZero();
                assertThat(q.executeUpdate("UPDATE permits.permit_product SET retired_at = CURRENT_TIMESTAMP, retired_by_id = '" + adminARole
                        + "' WHERE id = '" + foreign.id() + "'")).isZero();
                assertThat(q.executeUpdate("DELETE FROM permits.product_version_area WHERE version_id = '" + foreignDraft + "'")).isZero();
            }
            connection.rollback();
        }
        assertThat(count(owner, "SELECT count(*) FROM permits.product_version WHERE id = '" + draft + "' AND published_at IS NULL AND price = 100")).isEqualTo(1);
        assertThat(count(owner, "SELECT count(*) FROM permits.permit_product WHERE id = '" + product + "' AND retired_at IS NULL")).isEqualTo(1);
    }

    @Test
    void databaseRejectsInvalidCatalogRows() throws Exception {
        UUID vrbas = area("Vrbas", a, TODAY.minusYears(1), null);
        UUID sana = area("Sana", b, TODAY.minusYears(1), null);
        UUID una = area("Una", a, TODAY.minusYears(1), null);
        UUID federation = organization("Savez", "FEDERATION");
        String product = "INSERT INTO permits.permit_product(id,organization_id,created_by_id,created_at) VALUES (?,?,?,CURRENT_TIMESTAMP)";
        // A product belongs to an association and is opened by its administrator.
        assertSqlState("23514", () -> execute(product, UUID.randomUUID(), federation, adminARole));
        assertSqlState("23514", () -> execute(product, UUID.randomUUID(), a, operatorARole));
        assertSqlState("23514", () -> execute(product, UUID.randomUUID(), a, adminBRole));
        UUID id = UUID.randomUUID();
        execute(product, id, a, adminARole);

        String version = "INSERT INTO permits.product_version(id,product_id,name,purpose,membership_required,price,exemption_basis,duration,max_days,"
                + "valid_from,valid_until,created_by_id,created_at) VALUES (?,?,?,?,true,?,?,?,?,?::date,?::date,?,CURRENT_TIMESTAMP)";
        String from = TODAY.toString();
        for (Object[] invalid : List.<Object[]>of(
                new Object[] {" ", "STANDARD", 10, null, "DAY", null, from, null, adminARole},
                new Object[] {"Dnevna", "SEASONAL", 10, null, "DAY", null, from, null, adminARole},
                new Object[] {"Dnevna", "STANDARD", -1, null, "DAY", null, from, null, adminARole},
                new Object[] {"Dnevna", "STANDARD", 0, null, "DAY", null, from, null, adminARole},
                new Object[] {"Dnevna", "STANDARD", 10, "Odluka", "DAY", null, from, null, adminARole},
                new Object[] {"Dnevna", "STANDARD", 10, null, "WEEK", null, from, null, adminARole},
                new Object[] {"Dnevna", "STANDARD", 10, null, "DAY", 7, from, null, adminARole},
                new Object[] {"Dnevna", "STANDARD", 10, null, "DATE_RANGE", null, from, null, adminARole},
                new Object[] {"Dnevna", "STANDARD", 10, null, "DATE_RANGE", 400, from, null, adminARole},
                new Object[] {"Dnevna", "STANDARD", 10, null, "DAY", null, from, from, adminARole}))
            assertSqlState("23514", () -> execute(version, prepend(invalid, UUID.randomUUID(), id)));
        // Written by the administrator of the issuer, and only as a draft.
        assertSqlState("23514", () -> execute(version, UUID.randomUUID(), id, "Dnevna", "STANDARD", 10, null, "DAY", null, from, null, operatorARole));
        assertSqlState("23514", () -> execute(version, UUID.randomUUID(), id, "Dnevna", "STANDARD", 10, null, "DAY", null, from, null, adminBRole));
        UUID first = UUID.randomUUID();
        execute(version, first, id, "Dnevna", "STANDARD", 0, "Odluka", "DAY", null, from, null, adminARole);
        // One draft per product.
        assertSqlState("23505", () -> execute(version, UUID.randomUUID(), id, "Dnevna", "STANDARD", 10, null, "DAY", null, from, null, adminARole));
        assertSqlState("23514", () -> execute("INSERT INTO permits.product_version_area(version_id,area_id) VALUES (?,?)", first, sana));
        // Publishing needs a complete publication and at least one area.
        assertSqlState("23514", () -> execute("UPDATE permits.product_version SET published_at = CURRENT_TIMESTAMP WHERE id = ?", first));
        assertSqlState("23514", () -> execute("UPDATE permits.product_version SET published_at = CURRENT_TIMESTAMP, published_by_id = ? WHERE id = ?", adminARole, first));
        execute("INSERT INTO permits.product_version_area(version_id,area_id) VALUES (?,?)", first, vrbas);
        assertSqlState("23514", () -> execute("UPDATE permits.product_version SET published_at = CURRENT_TIMESTAMP, published_by_id = ? WHERE id = ?", operatorARole, first));
        execute("UPDATE permits.product_version SET published_at = CURRENT_TIMESTAMP, published_by_id = ? WHERE id = ?", adminARole, first);
        // Even the migration account does not change a published version or add to its coverage.
        assertSqlState("42501", () -> execute("UPDATE permits.product_version SET price = 5, exemption_basis = NULL WHERE id = ?", first));
        assertSqlState("42501", () -> execute("INSERT INTO permits.product_version_area(version_id,area_id) VALUES (?,?)", first, una));
        // Retiring is complete and done by the administrator of the issuer.
        assertSqlState("42501", () -> execute("UPDATE permits.permit_product SET retired_at = CURRENT_TIMESTAMP WHERE id = ?", id));
        assertSqlState("42501", () -> execute("UPDATE permits.permit_product SET retired_at = CURRENT_TIMESTAMP, retired_by_id = ? WHERE id = ?", operatorARole, id));
        execute("UPDATE permits.permit_product SET retired_at = CURRENT_TIMESTAMP, retired_by_id = ? WHERE id = ?", adminARole, id);
        assertSqlState("23514", () -> execute(version, UUID.randomUUID(), id, "Dnevna", "STANDARD", 10, null, "DAY", null,
                TODAY.plusDays(1).toString(), null, adminARole));
        assertSqlState("23503", () -> execute("DELETE FROM permits.permit_product WHERE id = ?", id));
        assertSqlState("23503", () -> execute("DELETE FROM waters.fishing_area WHERE id = ?", vrbas));
    }

    private static Object[] prepend(Object[] values, Object... first) {
        var all = new Object[first.length + values.length];
        System.arraycopy(first, 0, all, 0, first.length);
        System.arraycopy(values, 0, all, first.length, values.length);
        return all;
    }
    private Callable<Boolean> attempt(CountDownLatch start, Callable<?> action) {
        return () -> {
            start.await();
            try { action.call(); return true; }
            catch (IllegalStateException refused) { return false; }
        };
    }
    private UUID area(String name, UUID organization, LocalDate from, LocalDate until) throws SQLException {
        UUID id = UUID.randomUUID(); areas.add(id);
        execute("INSERT INTO waters.fishing_area(id,name) VALUES (?,?)", id, name);
        execute("INSERT INTO waters.area_jurisdiction(id,area_id,organization_id,valid_from,valid_until,basis) VALUES (?,?,?,?,?,'Rješenje 1/2026')",
                UUID.randomUUID(), id, organization, Timestamp.from(from.atStartOfDay(ZONE).toInstant()),
                until == null ? null : Timestamp.from(until.atStartOfDay(ZONE).toInstant()));
        return id;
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
