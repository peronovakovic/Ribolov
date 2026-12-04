package ba.ribolov.people.internal;

import ba.ribolov.access.api.OperationalAccess;
import ba.ribolov.access.api.Role;
import ba.ribolov.people.internal.application.DuplicateCandidates;
import ba.ribolov.people.internal.application.PersonRegistry;
import ba.ribolov.people.model.IdentityStatus;
import ba.ribolov.people.model.VerificationMethod;
import jakarta.persistence.EntityNotFoundException;
import java.sql.*;
import java.time.Instant;
import java.time.LocalDate;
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
class PostgresPeopleIT {
    private static final String ISSUER = "https://identity.example.test";
    private static final LocalDate BIRTH = LocalDate.of(1990, 5, 17);
    @Autowired PersonRegistry registry;
    @Autowired DataSource runtime;
    private Connection owner;
    private final List<UUID> users = new ArrayList<>(), organizations = new ArrayList<>();
    private UUID operatorA, adminA, operatorB, wardenA, sys, a, b;
    private UUID operatorARole, adminARole, operatorBRole, wardenARole, sysRole;

    @BeforeEach
    void fixtures() throws Exception {
        owner = DriverManager.getConnection(System.getenv("IT_DATABASE_URL"), System.getenv("IT_MIGRATION_USERNAME"), System.getenv("IT_MIGRATION_PASSWORD"));
        operatorA = user("Operater A"); adminA = user("Admin A"); operatorB = user("Operater B");
        wardenA = user("Čuvar A"); sys = user("System");
        a = organization("A"); b = organization("B");
        operatorARole = role(operatorA, a, "OPERATOR");
        adminARole = role(adminA, a, "ASSOCIATION_ADMIN");
        operatorBRole = role(operatorB, b, "OPERATOR");
        wardenARole = role(wardenA, a, "WARDEN");
        sysRole = role(sys, null, "SYSTEM_ADMIN");
    }
    @AfterEach
    void cleanup() throws Exception {
        if (owner == null) return;
        try {
            for (UUID organization : organizations) {
                var people = new ArrayList<UUID>();
                try (var q = owner.prepareStatement("SELECT person_id FROM people.person_registration WHERE organization_id = ?")) {
                    q.setObject(1, organization);
                    try (var rows = q.executeQuery()) { while (rows.next()) people.add(rows.getObject(1, UUID.class)); }
                }
                for (UUID person : people) {
                    execute("DELETE FROM people.person_event WHERE person_id = ?", person);
                    execute("DELETE FROM people.identity_verification WHERE person_id = ?", person);
                    execute("DELETE FROM people.person_registration WHERE person_id = ?", person);
                    execute("DELETE FROM people.person WHERE id = ?", person);
                }
            }
            for (UUID id : users) execute("DELETE FROM access.role_assignment WHERE user_id = ?", id);
            for (UUID id : organizations) execute("DELETE FROM organizations.organization WHERE id = ?", id);
            for (UUID id : users) execute("DELETE FROM access.application_user WHERE id = ?", id);
        } finally { owner.close(); users.clear(); organizations.clear(); }
    }

    @Test
    void staffKeepPeopleWithRuntimeAccountAndAssociationsAreIsolated() {
        var created = registry.register(caller(operatorA), operatorARole, register("Marko", "Šarić", false));
        UUID id = created.person().id();
        assertThat(created.registeredBy()).isEqualTo("Operater A");
        assertThat(registry.list(caller(adminA), adminARole, "saric marko", 0).items()).extracting(PersonRegistry.View::id).containsExactly(id);
        assertThatThrownBy(() -> registry.register(caller(adminA), adminARole, register("MARKO", "šarić", false))).isInstanceOf(DuplicateCandidates.class);

        // The administrator reads who among the staff made the check, without any wider user search.
        var verified = registry.verifyIdentity(caller(operatorA), operatorARole, id,
                new PersonRegistry.Verify(created.person().version(), VerificationMethod.PASSPORT, null));
        assertThat(verified.person().identityStatus()).isEqualTo(IdentityStatus.VERIFIED);
        assertThat(registry.get(caller(adminA), adminARole, id).verifications()).singleElement()
                .satisfies(check -> assertThat(check.verifiedBy()).isEqualTo("Operater A"));
        var renamed = registry.update(caller(adminA), adminARole, id, new PersonRegistry.Update(verified.person().version(),
                "Marko", "Šarić-Ilić", BIRTH, "RS", "marko@example.test", null, "Promjena prezimena"));
        assertThat(renamed.person().identityStatus()).isEqualTo(IdentityStatus.UNVERIFIED);
        assertThat(renamed.person().version()).isGreaterThan(verified.person().version());
        assertThatThrownBy(() -> registry.update(caller(operatorA), operatorARole, id, new PersonRegistry.Update(verified.person().version(),
                "Marko", "Šarić", BIRTH, "RS", null, null, "Zastarjelo"))).isInstanceOf(jakarta.persistence.OptimisticLockException.class);

        var events = registry.events(caller(adminA), adminARole, id, 0).items();
        assertThat(events).extracting(PersonRegistry.EventView::action).containsExactlyInAnyOrder("PERSON_REGISTERED", "IDENTITY_VERIFIED", "PERSON_UPDATED");
        assertThat(events).filteredOn(event -> event.action().equals("PERSON_UPDATED")).singleElement().satisfies(event -> {
            assertThat(event.previousLastName()).isEqualTo("Šarić");
            assertThat(event.actor()).isEqualTo("Admin A");
            assertThat(event.actorRole()).isEqualTo(Role.ASSOCIATION_ADMIN);
        });
        assertThatThrownBy(() -> registry.events(caller(operatorA), operatorARole, id, 0)).isInstanceOf(AccessDeniedException.class);

        assertThat(registry.list(caller(operatorB), operatorBRole, "", 0).items()).isEmpty();
        assertThatThrownBy(() -> registry.get(caller(operatorB), operatorBRole, id)).isInstanceOf(EntityNotFoundException.class);
        assertThatThrownBy(() -> registry.update(caller(operatorB), operatorBRole, id, new PersonRegistry.Update(renamed.person().version(),
                "Marko", "Šarić", BIRTH, null, null, null, "Tuđa osoba"))).isInstanceOf(EntityNotFoundException.class);
        var separate = registry.register(caller(operatorB), operatorBRole, register("Marko", "Šarić-Ilić", false));
        assertThat(separate.person().id()).isNotEqualTo(id);
        assertThat(registry.list(caller(operatorA), operatorARole, "", 0).items()).hasSize(1);
        assertThatThrownBy(() -> registry.list(caller(sys), sysRole, "", 0)).isInstanceOf(AccessDeniedException.class);
        assertThatThrownBy(() -> registry.list(caller(wardenA), wardenARole, "", 0)).isInstanceOf(AccessDeniedException.class);
    }

    @Test
    void failedAuditValidationRollsBackTheChange() throws Exception {
        var created = registry.register(caller(operatorA), operatorARole, register("Ana", "Marić", false));
        assertThatThrownBy(() -> registry.update(caller(operatorA), operatorARole, created.person().id(), new PersonRegistry.Update(
                created.person().version(), "Ana", "Marić", BIRTH, "BA", "nije-adresa", null, "Dopuna kontakta"))).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> registry.update(caller(operatorA), operatorARole, created.person().id(), new PersonRegistry.Update(
                created.person().version(), "Ana", "Kovač", BIRTH, "BA", null, null, " "))).isInstanceOf(IllegalArgumentException.class);
        assertThat(count(owner, "SELECT count(*) FROM people.person WHERE id = '" + created.person().id() + "' AND last_name = 'Marić' AND version = " + created.person().version())).isEqualTo(1);
        assertThat(count(owner, "SELECT count(*) FROM people.person_event WHERE person_id = '" + created.person().id() + "'")).isEqualTo(1);
    }

    @Test
    void rowPoliciesIsolatePeopleAndProtectHistory() throws Exception {
        UUID mine = registry.register(caller(operatorA), operatorARole, register("Marko", "Šarić", false)).person().id();
        UUID foreign = registry.register(caller(operatorB), operatorBRole, register("Petar", "Ilić", false)).person().id();
        List<String> tables = List.of("people.person", "people.person_registration", "people.identity_verification", "people.person_event");
        try (var connection = runtime.getConnection()) {
            connection.setAutoCommit(false);
            // No identity, a warden, the administrative context and the system level see no personal data.
            for (String table : tables) assertThat(count(connection, "SELECT count(*) FROM " + table)).as(table).isZero();
            connection.rollback();
            operational(connection, wardenA, wardenARole, "2");
            for (String table : tables) assertThat(count(connection, "SELECT count(*) FROM " + table)).as(table).isZero();
            connection.rollback();
            operational(connection, operatorA, operatorARole, "1");
            for (String table : tables) assertThat(count(connection, "SELECT count(*) FROM " + table)).as(table).isZero();
            connection.rollback();
            administrative(connection, adminA, adminARole);
            for (String table : tables) assertThat(count(connection, "SELECT count(*) FROM " + table)).as(table).isZero();
            connection.rollback();
            administrative(connection, sys, sysRole);
            for (String table : tables) assertThat(count(connection, "SELECT count(*) FROM " + table)).as(table).isZero();
            connection.rollback();

            operational(connection, operatorA, operatorARole, "2");
            assertThat(count(connection, "SELECT count(*) FROM people.person")).isEqualTo(1);
            assertThat(count(connection, "SELECT count(*) FROM people.person WHERE id = '" + foreign + "'")).isZero();
            assertThat(count(connection, "SELECT count(*) FROM people.person_registration")).isEqualTo(1);
            // Operators write the audit but do not read it; staff see only accounts of their own association.
            assertThat(count(connection, "SELECT count(*) FROM people.person_event")).isZero();
            assertThat(count(connection, "SELECT count(*) FROM access.application_user")).isEqualTo(3);
            assertThat(count(connection, "SELECT count(*) FROM access.role_assignment")).isEqualTo(3);
            assertThat(count(connection, "SELECT count(*) FROM organizations.organization")).isEqualTo(1);
            connection.rollback();
            operational(connection, adminA, adminARole, "2");
            assertThat(count(connection, "SELECT count(*) FROM people.person_event")).isEqualTo(1);
            connection.rollback();

            // Knowing an identifier is not enough to attach, change or impersonate.
            for (String forbidden : List.of(
                    "INSERT INTO people.person_registration(id,person_id,organization_id,registered_by_id,registered_at) VALUES ('" + UUID.randomUUID() + "','" + foreign + "','" + a + "','" + operatorARole + "',CURRENT_TIMESTAMP)",
                    "INSERT INTO people.identity_verification(id,person_id,verified_by_id,method,verified_at) VALUES ('" + UUID.randomUUID() + "','" + foreign + "','" + operatorARole + "','ID_CARD',CURRENT_TIMESTAMP)",
                    "INSERT INTO people.identity_verification(id,person_id,verified_by_id,method,verified_at) VALUES ('" + UUID.randomUUID() + "','" + mine + "','" + adminARole + "','ID_CARD',CURRENT_TIMESTAMP)",
                    "INSERT INTO people.person_event(id,occurred_at,actor_id,organization_id,person_id,action) VALUES ('" + UUID.randomUUID() + "',CURRENT_TIMESTAMP,'" + adminARole + "','" + a + "','" + mine + "','PERSON_UPDATED')",
                    "INSERT INTO people.person_event(id,occurred_at,actor_id,organization_id,person_id,action) VALUES ('" + UUID.randomUUID() + "',CURRENT_TIMESTAMP,'" + operatorARole + "','" + a + "','" + foreign + "','PERSON_UPDATED')",
                    "DELETE FROM people.person", "DELETE FROM people.person_registration", "DELETE FROM people.person_event",
                    "UPDATE people.person_event SET reason = 'Izmijenjeno'", "UPDATE people.identity_verification SET note = 'Izmijenjeno'",
                    "UPDATE people.person_registration SET organization_id = '" + b + "'", "UPDATE people.person SET id = '" + UUID.randomUUID() + "'")) {
                operational(connection, operatorA, operatorARole, "2");
                try (var q = connection.createStatement()) { assertSqlState("42501", () -> q.executeUpdate(forbidden)); }
                connection.rollback();
            }
            operational(connection, operatorA, operatorARole, "2");
            try (var q = connection.createStatement()) {
                assertThat(q.executeUpdate("UPDATE people.person SET phone = '065 000 000' WHERE id = '" + foreign + "'")).isZero();
                assertThat(q.executeUpdate("UPDATE people.person SET phone = '065 000 000' WHERE id = '" + mine + "'")).isEqualTo(1);
            }
            connection.rollback();
            operational(connection, wardenA, wardenARole, "2");
            try (var q = connection.createStatement()) {
                assertSqlState("42501", () -> q.executeUpdate("INSERT INTO people.person(id,first_name,last_name,normalized_name,birth_date,identity_status) VALUES ('" + UUID.randomUUID() + "','Ana','Marić','ana maric','1990-01-01','UNVERIFIED')"));
            }
            connection.rollback();
        }
    }

    @Test
    void databaseRejectsInvalidPeopleRows() throws Exception {
        UUID person = registry.register(caller(operatorA), operatorARole, register("Marko", "Šarić", false)).person().id();
        String insert = "INSERT INTO people.person(id,first_name,last_name,normalized_name,birth_date,residence_country,email,identity_status) VALUES (?,'Ana','Marić','ana maric','1990-01-01',?,?,?)";
        assertSqlState("23514", () -> execute(insert, UUID.randomUUID(), "ba", null, "UNVERIFIED"));
        assertSqlState("23514", () -> execute(insert, UUID.randomUUID(), "BA", "Ana@Example.test", "UNVERIFIED"));
        assertSqlState("23514", () -> execute(insert, UUID.randomUUID(), "BA", null, "CONFIRMED"));
        String registration = "INSERT INTO people.person_registration(id,person_id,organization_id,registered_by_id,registered_at) VALUES (?,?,?,?,CURRENT_TIMESTAMP)";
        assertSqlState("23514", () -> execute(registration, UUID.randomUUID(), person, a, wardenARole));
        assertSqlState("23514", () -> execute(registration, UUID.randomUUID(), person, b, operatorARole));
        assertSqlState("23505", () -> execute(registration, UUID.randomUUID(), person, a, adminARole));
        assertSqlState("23514", () -> execute("INSERT INTO people.identity_verification(id,person_id,verified_by_id,method,verified_at) VALUES (?,?,?,'OTHER',CURRENT_TIMESTAMP)",
                UUID.randomUUID(), person, operatorARole));
        assertSqlState("23503", () -> execute("DELETE FROM people.person WHERE id = ?", person));
    }

    private PersonRegistry.Register register(String firstName, String lastName, boolean confirmedDistinct) {
        return new PersonRegistry.Register(firstName, lastName, BIRTH, "BA", null, null, confirmedDistinct);
    }
    private OperationalAccess.Caller caller(UUID id) { return new OperationalAccess.Caller(ISSUER, id.toString(), "2", Instant.now()); }
    private void operational(Connection c, UUID user, UUID assignment, String acr) throws SQLException {
        try (var q = c.prepareStatement("SELECT set_config('ribolov.issuer', ?, true), set_config('ribolov.subject', ?, true),"
                + " set_config('ribolov.operation_assignment_id', ?, true), set_config('ribolov.acr', ?, true)")) {
            q.setString(1, ISSUER); q.setString(2, user.toString()); q.setString(3, assignment.toString()); q.setString(4, acr); q.execute();
        }
    }
    private void administrative(Connection c, UUID user, UUID assignment) throws SQLException {
        try (var q = c.prepareStatement("SELECT set_config('ribolov.issuer', ?, true), set_config('ribolov.subject', ?, true),"
                + " set_config('ribolov.assignment_id', ?, true), set_config('ribolov.acr', '2', true), set_config('ribolov.auth_time', ?, true)")) {
            q.setString(1, ISSUER); q.setString(2, user.toString()); q.setString(3, assignment.toString()); q.setString(4, Long.toString(Instant.now().getEpochSecond())); q.execute();
        }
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
        execute("INSERT INTO access.role_assignment(id,user_id,organization_id,role,valid_from) VALUES (?,?,?,?,CURRENT_TIMESTAMP - interval '1 hour')", id, user, organization, role); return id;
    }
    private void execute(String sql, Object... values) throws SQLException {
        try (var q = owner.prepareStatement(sql)) { for (int i = 0; i < values.length; i++) q.setObject(i + 1, values[i]); q.executeUpdate(); }
    }
    private int count(Connection c, String sql) throws SQLException {
        try (var q = c.createStatement(); var rows = q.executeQuery(sql)) { rows.next(); return rows.getInt(1); }
    }
    private void assertSqlState(String state, SqlAction action) {
        assertThatThrownBy(action::run).isInstanceOf(SQLException.class).satisfies(e -> assertThat(((SQLException) e).getSQLState()).isEqualTo(state));
    }
    @FunctionalInterface private interface SqlAction { void run() throws SQLException; }
}
