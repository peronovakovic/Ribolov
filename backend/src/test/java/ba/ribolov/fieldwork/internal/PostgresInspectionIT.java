package ba.ribolov.fieldwork.internal;

import ba.ribolov.access.api.OperationalAccess;
import ba.ribolov.billing.api.PermitCharges.RecordPayment;
import ba.ribolov.fieldwork.internal.application.InspectionRegister;
import ba.ribolov.fieldwork.internal.application.InspectionRegister.InspectionView;
import ba.ribolov.fieldwork.internal.application.InspectionRegister.Save;
import ba.ribolov.fieldwork.internal.application.InspectionRegister.Supplement;
import ba.ribolov.fieldwork.internal.domain.Inspection.Irregularity;
import ba.ribolov.people.internal.application.PersonRegistry;
import ba.ribolov.people.model.VerificationMethod;
import ba.ribolov.permits.api.PermitChecks.Verdict;
import ba.ribolov.permits.internal.application.IssuedPermits;
import ba.ribolov.permits.internal.application.PermitCatalog;
import ba.ribolov.permits.internal.application.PermitCatalog.Confirm;
import ba.ribolov.permits.internal.application.PermitCatalog.Draft;
import ba.ribolov.permits.internal.application.PermitRequests;
import ba.ribolov.permits.internal.application.PermitRequests.Submit;
import ba.ribolov.rules.internal.application.FishingBanRegister;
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
import static ba.ribolov.billing.model.Payment.Method.CASH;
import static ba.ribolov.fieldwork.internal.domain.Inspection.Document.*;
import static ba.ribolov.fieldwork.internal.domain.Inspection.Finding.*;
import static ba.ribolov.fieldwork.internal.domain.Inspection.NumberSource.*;
import static ba.ribolov.permits.internal.domain.ProductVersion.Duration.DAY;
import static ba.ribolov.permits.internal.domain.ProductVersion.Purpose.STANDARD;
import static org.assertj.core.api.Assertions.*;

@SpringBootTest(properties = {
        "spring.datasource.url=${IT_DATABASE_URL}", "spring.datasource.username=${IT_DATABASE_USERNAME}",
        "spring.datasource.password=${IT_DATABASE_PASSWORD}", "spring.flyway.enabled=true",
        "spring.flyway.url=${IT_DATABASE_URL}", "spring.flyway.user=${IT_MIGRATION_USERNAME}",
        "spring.flyway.password=${IT_MIGRATION_PASSWORD}", "spring.jpa.hibernate.ddl-auto=validate",
        "ribolov.database.identity-context=true"
})
@ActiveProfiles("test")
class PostgresInspectionIT {
    private static final String ISSUER = "https://identity.example.test";
    private static final ZoneId ZONE = ZoneId.of("Europe/Sarajevo");
    private static final LocalDate TODAY = LocalDate.now(ZONE);
    private static final String INSERT = "INSERT INTO fieldwork.inspection(id,organization_id,inspector_id,authorization_id,area_id,location_method,"
            + "document,finding,note,recorded_at) VALUES ('%s','%s','%s','%s','%s','MANUAL','NOT_PRESENTED','%s',%s,%s)";
    private static final String SUPPLEMENT = "INSERT INTO fieldwork.inspection_supplement(id,inspection_id,kind,author_id,text,added_at)"
            + " VALUES ('%s','%s','%s','%s','Dopuna',%s)";
    @Autowired PermitCatalog catalog;
    @Autowired PermitRequests requests;
    @Autowired IssuedPermits permits;
    @Autowired PersonRegistry people;
    @Autowired FishingBanRegister bans;
    @Autowired InspectionRegister inspections;
    @Autowired DataSource runtime;
    private Connection owner;
    private final List<UUID> users = new ArrayList<>(), organizations = new ArrayList<>(), areas = new ArrayList<>();
    private UUID admin, operator, warden, colleague, adminB, wardenB, a, b;
    private UUID adminRole, operatorRole, wardenRole, colleagueRole, adminBRole, wardenBRole;
    private UUID vrbas, una, drina, territory, colleagueTerritory, territoryB;
    private String number;
    private UUID permitId;

    @BeforeEach
    void fixtures() throws Exception {
        owner = DriverManager.getConnection(System.getenv("IT_DATABASE_URL"), System.getenv("IT_MIGRATION_USERNAME"), System.getenv("IT_MIGRATION_PASSWORD"));
        admin = user("Admin A"); operator = user("Operater A"); warden = user("Čuvar A"); colleague = user("Kolega A");
        adminB = user("Admin B"); wardenB = user("Čuvar B");
        a = organization("A"); b = organization("B");
        adminRole = role(admin, a, "ASSOCIATION_ADMIN"); operatorRole = role(operator, a, "OPERATOR");
        wardenRole = role(warden, a, "WARDEN"); colleagueRole = role(colleague, a, "WARDEN");
        adminBRole = role(adminB, b, "ASSOCIATION_ADMIN"); wardenBRole = role(wardenB, b, "WARDEN");
        vrbas = area("Vrbas", a); una = area("Una", a); drina = area("Drina", b);
        territory = assign(wardenRole, vrbas); colleagueTerritory = assign(colleagueRole, vrbas); territoryB = assign(wardenBRole, drina);
        var created = catalog.create(caller(admin), adminRole, new Draft(null, "Dnevna", STANDARD, false, "20", null, DAY, null, TODAY, null, null, List.of(vrbas)));
        catalog.publish(caller(admin), adminRole, created.id(), new Confirm(created.versions().get(0).version()));
        var person = people.register(caller(operator), operatorRole, new PersonRegistry.Register("Marko", "Šarić", LocalDate.of(1990, 5, 17), "BA", null, null, false)).person();
        people.verifyIdentity(caller(operator), operatorRole, person.id(), new PersonRegistry.Verify(person.version(), VerificationMethod.ID_CARD, null));
        var entered = requests.create(caller(operator), operatorRole, new Submit(person.id(), created.id(), TODAY, null));
        UUID id = entered.request().id();
        requests.approve(caller(operator), operatorRole, id, new PermitRequests.Confirm(entered.request().version()));
        requests.pay(caller(operator), operatorRole, id, UUID.randomUUID(), new RecordPayment(CASH, "20", TODAY, "D-1", null));
        var permit = requests.issue(caller(operator), operatorRole, id).permit();
        number = permit.number(); permitId = permit.id();
    }
    @AfterEach
    void cleanup() throws Exception {
        if (owner == null) return;
        try {
            for (UUID organization : organizations) {
                execute("DELETE FROM fieldwork.inspection_supplement WHERE inspection_id IN (SELECT id FROM fieldwork.inspection WHERE organization_id = ?)", organization);
                execute("DELETE FROM fieldwork.inspection WHERE organization_id = ?", organization);
                execute("DELETE FROM permits.permit WHERE organization_id = ?", organization);
                execute("DELETE FROM permits.permit_request WHERE organization_id = ?", organization);
                execute("DELETE FROM billing.payment WHERE organization_id = ?", organization);
                execute("DELETE FROM billing.obligation WHERE organization_id = ?", organization);
                execute("DELETE FROM rules.fishing_ban WHERE organization_id = ?", organization);
                execute("DELETE FROM permits.product_version_area WHERE version_id IN (SELECT v.id FROM permits.product_version v"
                        + " JOIN permits.permit_product p ON p.id = v.product_id WHERE p.organization_id = ?)", organization);
                execute("DELETE FROM permits.product_version WHERE product_id IN (SELECT id FROM permits.permit_product WHERE organization_id = ?)", organization);
                execute("DELETE FROM permits.permit_product WHERE organization_id = ?", organization);
            }
            execute("DELETE FROM permits.permit_number WHERE NOT EXISTS (SELECT 1 FROM permits.permit)");
            for (UUID organization : organizations) {
                var persons = new ArrayList<UUID>();
                try (var q = owner.prepareStatement("SELECT person_id FROM people.person_registration WHERE organization_id = ?")) {
                    q.setObject(1, organization);
                    try (var rows = q.executeQuery()) { while (rows.next()) persons.add(rows.getObject(1, UUID.class)); }
                }
                for (UUID person : persons) {
                    execute("DELETE FROM people.person_event WHERE person_id = ?", person);
                    execute("DELETE FROM people.identity_verification WHERE person_id = ?", person);
                    execute("DELETE FROM people.person_registration WHERE person_id = ?", person);
                    execute("DELETE FROM people.person WHERE id = ?", person);
                }
            }
            for (UUID area : areas) {
                execute("DELETE FROM access.territorial_authorization WHERE area_id = ?", area);
                execute("DELETE FROM waters.area_jurisdiction WHERE area_id = ?", area);
                execute("DELETE FROM waters.fishing_area WHERE id = ?", area);
            }
            for (UUID id : users) execute("DELETE FROM access.role_assignment WHERE user_id = ?", id);
            for (UUID id : organizations) execute("DELETE FROM organizations.organization WHERE id = ?", id);
            for (UUID id : users) execute("DELETE FROM access.application_user WHERE id = ?", id);
        } finally { owner.close(); users.clear(); organizations.clear(); areas.clear(); }
    }

    @Test
    void wardenAndAdministratorWorkThroughTheirOwnRowPolicies() throws Exception {
        bans.publish(caller(admin), adminRole, new FishingBanRegister.Publish(vrbas, TODAY, TODAY, "Mrijest"));
        var check = permits.check(caller(warden), wardenRole, number, vrbas, null);
        assertThat(check.verdict()).isEqualTo(Verdict.FISHING_BANNED);
        var request = new Save(UUID.randomUUID(), vrbas, PERMIT, number, QR, check.checkedAt(), check.verdict(), IRREGULARITY, Irregularity.PLACE_NOT_ALLOWED,
                "Lovio u zabrani");
        var saved = inspections.save(caller(warden), wardenRole, request);
        assertThat(saved.created()).isTrue();
        assertThat(saved.inspection().permit().holder()).isEqualTo("Marko Šarić");
        assertThat(inspections.save(caller(warden), wardenRole, request)).isEqualTo(new InspectionRegister.Saved(saved.inspection(), false));
        var other = inspections.save(caller(colleague), colleagueRole,
                new Save(UUID.randomUUID(), vrbas, NOT_PRESENTED, null, null, null, null, INCONCLUSIVE, null, "Nema dokumenata")).inspection();
        // The identifier of an inspection that the warden does not see is still taken.
        assertThatThrownBy(() -> inspections.save(caller(warden), wardenRole,
                new Save(other.id(), vrbas, NOT_PRESENTED, null, null, null, null, INCONCLUSIVE, null, "Nema dokumenata")))
                .isInstanceOf(org.hibernate.exception.ConstraintViolationException.class);

        inspections.supplement(caller(warden), wardenRole, saved.inspection().id(), new Supplement(UUID.randomUUID(), "Napustio je mjesto"));
        inspections.supplement(caller(admin), adminRole, saved.inspection().id(), new Supplement(UUID.randomUUID(), "Pregledano"));
        assertThatThrownBy(() -> inspections.supplement(caller(warden), wardenRole, other.id(), new Supplement(UUID.randomUUID(), "Tuđa")))
                .isInstanceOf(EntityNotFoundException.class);

        assertThat(list(warden, wardenRole)).singleElement().satisfies(view -> {
            assertThat(view.inspector()).isEqualTo("Čuvar A");
            assertThat(view.supplements()).extracting(InspectionRegister.SupplementView::text).containsExactly("Napustio je mjesto", "Pregledano");
            assertThat(view.supplements()).extracting(InspectionRegister.SupplementView::author).containsOnlyNulls();
        });
        var all = list(admin, adminRole);
        assertThat(all).extracting(InspectionView::inspector).containsExactly("Kolega A", "Čuvar A");
        assertThat(all.get(1).supplements()).extracting(InspectionRegister.SupplementView::author).containsExactly("Čuvar A", "Admin A");
        assertThat(list(adminB, adminBRole)).isEmpty();
        assertThatThrownBy(() -> list(operator, operatorRole)).isInstanceOf(AccessDeniedException.class);

        // A warden whose role ended stays named in the administrator's view; with a new role it sees its own again.
        execute("UPDATE access.territorial_authorization SET revoked_at = CURRENT_TIMESTAMP WHERE id = ?", territory);
        execute("UPDATE access.role_assignment SET revoked_at = CURRENT_TIMESTAMP WHERE id = ?", wardenRole);
        assertThat(list(admin, adminRole)).extracting(InspectionView::inspector).containsExactly("Kolega A", "Čuvar A");
        UUID renewed = role(warden, a, "WARDEN");
        assertThatThrownBy(() -> list(warden, renewed)).isInstanceOf(AccessDeniedException.class);
        assign(renewed, una);
        assertThat(list(warden, renewed)).extracting(InspectionView::id).containsExactly(saved.inspection().id());
        assertThat(inspections.supplement(caller(warden), renewed, saved.inspection().id(), new Supplement(UUID.randomUUID(), "Nova uloga")).inspection()
                .supplements()).hasSize(3);
    }

    @Test
    void runtimeAccountNeitherForgesNorChangesAnInspection() throws Exception {
        UUID own = inspections.save(caller(warden), wardenRole,
                new Save(UUID.randomUUID(), vrbas, NOT_PRESENTED, null, null, null, null, INCONCLUSIVE, null, "Nema dokumenata")).inspection().id();
        UUID other = inspections.save(caller(colleague), colleagueRole,
                new Save(UUID.randomUUID(), vrbas, NOT_PRESENTED, null, null, null, null, INCONCLUSIVE, null, "Nema dokumenata")).inspection().id();
        String now = "CURRENT_TIMESTAMP";
        try (var connection = runtime.getConnection()) {
            connection.setAutoCommit(false);
            operational(connection, warden, wardenRole);
            assertThat(count(connection, "SELECT count(*) FROM fieldwork.inspection")).isEqualTo(1);
            // In another warden's name or authorization, in another area or association, backdated or unexplained.
            refused(connection, INSERT.formatted(UUID.randomUUID(), a, colleague, colleagueTerritory, vrbas, "INCONCLUSIVE", "'Opis'", now));
            refused(connection, INSERT.formatted(UUID.randomUUID(), a, warden, colleagueTerritory, vrbas, "INCONCLUSIVE", "'Opis'", now));
            refused(connection, INSERT.formatted(UUID.randomUUID(), a, warden, territory, una, "INCONCLUSIVE", "'Opis'", now));
            refused(connection, INSERT.formatted(UUID.randomUUID(), b, warden, territory, vrbas, "INCONCLUSIVE", "'Opis'", now));
            refused(connection, INSERT.formatted(UUID.randomUUID(), b, wardenB, territoryB, drina, "INCONCLUSIVE", "'Opis'", now));
            refused(connection, INSERT.formatted(UUID.randomUUID(), a, warden, territory, vrbas, "INCONCLUSIVE", "'Opis'", now + " - interval '1 day'"));
            refused(connection, INSERT.formatted(UUID.randomUUID(), a, warden, territory, vrbas, "NO_IRREGULARITY", "NULL", now));
            refused(connection, INSERT.formatted(UUID.randomUUID(), a, warden, territory, vrbas, "IRREGULARITY", "'Opis'", now));
            refused(connection, SUPPLEMENT.formatted(UUID.randomUUID(), other, "SUPPLEMENT", wardenRole, now));
            refused(connection, SUPPLEMENT.formatted(UUID.randomUUID(), own, "ADMINISTRATIVE_NOTE", adminRole, now));
            refused(connection, SUPPLEMENT.formatted(UUID.randomUUID(), own, "SUPPLEMENT", wardenRole, now + " - interval '1 day'"));
            // Nothing is changed or deleted, not even the warden's own.
            refused(connection, "UPDATE fieldwork.inspection SET note = 'Drugo'");
            refused(connection, "DELETE FROM fieldwork.inspection");
            refused(connection, "UPDATE fieldwork.inspection_supplement SET text = 'Drugo'");
            try (var q = connection.createStatement()) {
                assertThat(q.executeUpdate(INSERT.formatted(UUID.randomUUID(), a, warden, territory, vrbas, "INCONCLUSIVE", "'Opis'", now))).isEqualTo(1);
            }
            connection.rollback();

            operational(connection, admin, adminRole);
            assertThat(count(connection, "SELECT count(*) FROM fieldwork.inspection")).isEqualTo(2);
            refused(connection, INSERT.formatted(UUID.randomUUID(), a, warden, territory, vrbas, "INCONCLUSIVE", "'Opis'", now));
            refused(connection, SUPPLEMENT.formatted(UUID.randomUUID(), own, "SUPPLEMENT", wardenRole, now));
            refused(connection, "UPDATE fieldwork.inspection SET note = 'Drugo'");
            connection.rollback();

            for (var context : Map.of(operator, operatorRole, adminB, adminBRole, wardenB, wardenBRole).entrySet()) {
                operational(connection, context.getKey(), context.getValue());
                assertThat(count(connection, "SELECT count(*) FROM fieldwork.inspection")).isZero();
                assertThat(count(connection, "SELECT count(*) FROM fieldwork.inspection_supplement")).isZero();
                connection.rollback();
            }
            operational(connection, operator, operatorRole);
            refused(connection, SUPPLEMENT.formatted(UUID.randomUUID(), own, "ADMINISTRATIVE_NOTE", operatorRole, now));
            connection.rollback();

            // Without an authorization in effect the warden neither reads nor writes.
            execute("UPDATE access.territorial_authorization SET revoked_at = CURRENT_TIMESTAMP WHERE id = ?", territory);
            operational(connection, warden, wardenRole);
            assertThat(count(connection, "SELECT count(*) FROM fieldwork.inspection")).isZero();
            refused(connection, INSERT.formatted(UUID.randomUUID(), a, warden, territory, vrbas, "INCONCLUSIVE", "'Opis'", now));
            connection.rollback();
        }
    }

    @Test
    void sameInspectionSentAtOnceIsSavedOnce() throws Exception {
        var request = new Save(UUID.randomUUID(), vrbas, NOT_PRESENTED, null, null, null, null, INCONCLUSIVE, null, "Nema dokumenata");
        var start = new CountDownLatch(1);
        var pool = Executors.newFixedThreadPool(2);
        try {
            var attempts = new ArrayList<Future<Boolean>>();
            for (int i = 0; i < 2; i++) attempts.add(pool.submit(() -> {
                start.await();
                try { return inspections.save(caller(warden), wardenRole, request).created(); }
                catch (org.hibernate.exception.ConstraintViolationException conflict) { return false; }
            }));
            start.countDown();
            assertThat(List.of(attempts.get(0).get(30, TimeUnit.SECONDS), attempts.get(1).get(30, TimeUnit.SECONDS))).containsExactlyInAnyOrder(true, false);
        } finally { pool.shutdownNow(); }
        assertThat(inspections.save(caller(warden), wardenRole, request).created()).isFalse();
        assertThat(count(owner, "SELECT count(*) FROM fieldwork.inspection WHERE organization_id = '" + a + "'")).isEqualTo(1);
    }

    private List<InspectionView> list(UUID user, UUID context) { return inspections.list(caller(user), context, null, 0).items(); }
    /** Runs a statement that a privilege, a row policy, a trigger or a constraint must refuse, and goes on as before it. */
    private void refused(Connection connection, String sql) throws SQLException {
        var savepoint = connection.setSavepoint();
        try (var q = connection.createStatement()) {
            assertThatThrownBy(() -> q.executeUpdate(sql)).as(sql).isInstanceOf(SQLException.class)
                    .satisfies(e -> assertThat(((SQLException) e).getSQLState()).as(sql).isIn("42501", "23514"));
        } finally { connection.rollback(savepoint); }
    }
    private OperationalAccess.Caller caller(UUID id) { return new OperationalAccess.Caller(ISSUER, id.toString()); }
    private void operational(Connection c, UUID user, UUID assignment) throws SQLException {
        try (var q = c.prepareStatement("SELECT set_config('ribolov.issuer', ?, true), set_config('ribolov.subject', ?, true),"
                + " set_config('ribolov.operation_assignment_id', ?, true)")) {
            q.setString(1, ISSUER); q.setString(2, user.toString()); q.setString(3, assignment.toString()); q.execute();
        }
    }
    private UUID area(String name, UUID organization) throws SQLException {
        UUID id = UUID.randomUUID(); areas.add(id);
        execute("INSERT INTO waters.fishing_area(id,name) VALUES (?,?)", id, name);
        execute("INSERT INTO waters.area_jurisdiction(id,area_id,organization_id,valid_from,valid_until,basis) VALUES (?,?,?,?,NULL,'Rješenje 1/2026')",
                UUID.randomUUID(), id, organization, Timestamp.from(TODAY.minusYears(1).atStartOfDay(ZONE).toInstant()));
        return id;
    }
    private UUID assign(UUID assignment, UUID area) throws SQLException {
        UUID id = UUID.randomUUID();
        execute("INSERT INTO access.territorial_authorization(id,assignment_id,area_id,valid_from) VALUES (?,?,?,CURRENT_TIMESTAMP)", id, assignment, area);
        awaitStart();
        return id;
    }
    private UUID user(String name) throws SQLException {
        UUID id = UUID.randomUUID(); users.add(id);
        execute("INSERT INTO access.application_user(id,issuer,subject,display_name,active) VALUES (?,?,?,?,true)", id, ISSUER, id.toString(), name); return id;
    }
    private UUID organization(String name) throws SQLException {
        UUID id = UUID.randomUUID(); organizations.add(id);
        execute("INSERT INTO organizations.organization(id,name,type,status) VALUES (?,?,'ASSOCIATION','ACTIVE')", id, name); return id;
    }
    private UUID role(UUID user, UUID organization, String role) throws SQLException {
        UUID id = UUID.randomUUID();
        execute("INSERT INTO access.role_assignment(id,user_id,organization_id,role,valid_from) VALUES (?,?,?,?,CURRENT_TIMESTAMP)", id, user, organization, role);
        awaitStart();
        return id;
    }
    /** A grant starts now by the clock of the database, which can be a little ahead of the clock the application reads. */
    private void awaitStart() throws SQLException {
        try (var q = owner.createStatement(); var rows = q.executeQuery("SELECT clock_timestamp()")) {
            rows.next();
            var start = rows.getTimestamp(1).toInstant();
            while (!Instant.now().isAfter(start)) Thread.onSpinWait();
        }
    }
    private void execute(String sql, Object... values) throws SQLException {
        try (var q = owner.prepareStatement(sql)) {
            for (int i = 0; i < values.length; i++) q.setObject(i + 1, values[i]);
            q.executeUpdate();
        }
    }
    private int count(Connection c, String sql) throws SQLException {
        try (var q = c.createStatement(); var rows = q.executeQuery(sql)) { rows.next(); return rows.getInt(1); }
    }
}
