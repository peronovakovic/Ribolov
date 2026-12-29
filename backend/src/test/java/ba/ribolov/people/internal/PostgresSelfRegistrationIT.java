package ba.ribolov.people.internal;

import ba.ribolov.access.api.OperationalAccess;
import ba.ribolov.access.api.PortalAccounts;
import ba.ribolov.access.api.Role;
import ba.ribolov.access.internal.application.AccessContextService;
import ba.ribolov.people.internal.application.PersonRegistry;
import ba.ribolov.people.internal.application.SelfRegistration;
import java.sql.*;
import java.time.LocalDate;
import java.util.*;
import java.util.concurrent.*;
import javax.sql.DataSource;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.test.context.ActiveProfiles;
import static org.assertj.core.api.Assertions.*;

/** A profile opened without an invitation, through the runtime account and its row policies. */
@SpringBootTest(properties = {
        "spring.datasource.url=${IT_DATABASE_URL}", "spring.datasource.username=${IT_DATABASE_USERNAME}",
        "spring.datasource.password=${IT_DATABASE_PASSWORD}", "spring.flyway.enabled=true",
        "spring.flyway.url=${IT_DATABASE_URL}", "spring.flyway.user=${IT_MIGRATION_USERNAME}",
        "spring.flyway.password=${IT_MIGRATION_PASSWORD}", "spring.jpa.hibernate.ddl-auto=validate",
        "ribolov.database.identity-context=true"
})
@ActiveProfiles("test")
class PostgresSelfRegistrationIT {
    private static final String ISSUER = "https://identity.example.test";
    @Autowired SelfRegistration registration;
    @Autowired PersonRegistry registry;
    @Autowired AccessContextService contexts;
    @Autowired DataSource runtime;
    private Connection owner;
    private String subject, email;
    private UUID organization, operator, operatorRole;

    @BeforeEach
    void fixtures() throws Exception {
        owner = DriverManager.getConnection(System.getenv("IT_DATABASE_URL"), System.getenv("IT_MIGRATION_USERNAME"), System.getenv("IT_MIGRATION_PASSWORD"));
        subject = "self-" + UUID.randomUUID();
        email = subject + "@example.test";
        organization = UUID.randomUUID(); operator = UUID.randomUUID(); operatorRole = UUID.randomUUID();
        execute("INSERT INTO organizations.organization(id,name,type,status) VALUES (?,'Udruženje A','ASSOCIATION','ACTIVE')", organization);
        execute("INSERT INTO access.application_user(id,issuer,subject,display_name,active) VALUES (?,?,?,'Operater A',true)", operator, ISSUER, operator.toString());
        execute("INSERT INTO access.role_assignment(id,user_id,organization_id,role,valid_from) VALUES (?,?,?,'OPERATOR',CURRENT_TIMESTAMP - interval '1 hour')",
                operatorRole, operator, organization);
    }
    @AfterEach
    void cleanup() throws Exception {
        if (owner == null) return;
        try {
            execute("DELETE FROM people.person_account WHERE person_id IN (SELECT id FROM people.person WHERE email = ?)", email);
            execute("DELETE FROM people.person WHERE email = ?", email);
            execute("DELETE FROM access.role_assignment WHERE user_id IN (SELECT id FROM access.application_user WHERE subject IN (?,?))", subject, operator.toString());
            execute("DELETE FROM access.application_user WHERE subject IN (?,?)", subject, operator.toString());
            execute("DELETE FROM organizations.organization WHERE id = ?", organization);
        } finally { owner.close(); }
    }

    @Test
    void profileOpensOnceAndNoAssociationSeesIt() throws Exception {
        var profile = registration.open(caller(true), open());
        assertThat(profile.email()).isEqualTo(email);
        assertThat(contexts.available(ISSUER, subject)).singleElement().satisfies(context -> assertThat(context.role()).isEqualTo(Role.ANGLER));
        assertThat(count("SELECT count(*) FROM people.person p JOIN people.person_account a ON a.person_id = p.id WHERE p.identity_status = 'UNVERIFIED'"
                + " AND a.ended_at IS NULL AND p.email = '" + email + "'")).isEqualTo(1);
        assertThat(registry.list(new OperationalAccess.Caller(ISSUER, operator.toString()), operatorRole, "Šarić", 0).items()).isEmpty();
        assertThatThrownBy(() -> registration.open(caller(true), open())).isInstanceOf(IllegalStateException.class);

        execute("UPDATE people.person_account SET ended_at = CURRENT_TIMESTAMP + interval '1 second' WHERE person_id IN (SELECT id FROM people.person WHERE email = ?)", email);
        assertThatThrownBy(() -> registration.open(caller(true), open())).as("An ended link is not replaced").isInstanceOf(IllegalStateException.class);
        assertThat(people()).isEqualTo(1);
    }

    @Test
    void refusedProfileLeavesNothingBehind() throws Exception {
        assertThatThrownBy(() -> registration.open(caller(false), open())).isInstanceOf(AccessDeniedException.class);
        execute("INSERT INTO access.application_user(id,issuer,subject,display_name,active) VALUES (?,?,?,'Zatvoren',false)", UUID.randomUUID(), ISSUER, subject);
        assertThatThrownBy(() -> registration.open(caller(true), open())).isInstanceOf(RuntimeException.class);
        assertThat(people()).isZero();
        assertThat(count("SELECT count(*) FROM access.role_assignment r JOIN access.application_user u ON u.id = r.user_id WHERE u.subject = '" + subject + "'")).isZero();
    }

    @Test
    void onlyOneOfTwoSimultaneousRequestsSucceeds() throws Exception {
        var start = new CountDownLatch(1);
        try (var pool = Executors.newFixedThreadPool(2)) {
            var attempts = new ArrayList<Future<Boolean>>();
            for (int i = 0; i < 2; i++) attempts.add(pool.submit(() -> {
                start.await();
                try { registration.open(caller(true), open()); return true; } catch (RuntimeException refused) { return false; }
            }));
            start.countDown();
            int opened = 0;
            for (var attempt : attempts) if (attempt.get(30, TimeUnit.SECONDS)) opened++;
            assertThat(opened).isEqualTo(1);
        }
        assertThat(people()).isEqualTo(1);
    }

    @Test
    void rowPoliciesRefuseWhatTheApplicationNeverDoes() throws Exception {
        UUID recorded = UUID.randomUUID();
        // A person that an association keeps, with the same address: connecting it needs an invitation.
        execute("INSERT INTO people.person(id,version,first_name,last_name,normalized_name,birth_date,residence_country,email,identity_status)"
                + " VALUES (?,0,'Marko','Šarić','marko saric','1990-05-17','BA',?,'UNVERIFIED')", recorded, email);
        execute("INSERT INTO people.person_registration(id,person_id,organization_id,registered_by_id,registered_at) VALUES (?,?,?,?,CURRENT_TIMESTAMP)",
                UUID.randomUUID(), recorded, organization, operatorRole);
        UUID user = UUID.randomUUID();
        String account = "INSERT INTO access.application_user(id,issuer,subject,display_name,active) VALUES ('" + user + "','" + ISSUER + "','" + subject + "','Marko',true)";
        try (var c = runtime.getConnection()) {
            c.setAutoCommit(false);
            mode(c, true);
            refused(c, person(UUID.randomUUID(), "drugi@example.test", "UNVERIFIED"));
            mode(c, true);
            refused(c, person(UUID.randomUUID(), email, "VERIFIED"));
            mode(c, false);
            refused(c, person(UUID.randomUUID(), email, "UNVERIFIED"));
            mode(c, true);
            run(c, account);
            refused(c, "INSERT INTO people.person_account(id,version,person_id,user_id,linked_at) VALUES ('" + UUID.randomUUID() + "',0,'" + recorded + "','" + user + "',CURRENT_TIMESTAMP)");
            mode(c, true);
            run(c, account);
            refused(c, "INSERT INTO access.role_assignment(id,user_id,organization_id,role,valid_from) VALUES ('" + UUID.randomUUID() + "','" + user + "','" + organization + "','OPERATOR',CURRENT_TIMESTAMP)");
            mode(c, true);
            try (var q = c.createStatement(); var rows = q.executeQuery("SELECT count(*) FROM people.person")) {
                rows.next();
                assertThat(rows.getInt(1)).as("The mode reads nobody's data").isZero();
            }
            c.rollback();
        } finally {
            execute("DELETE FROM people.person_registration WHERE person_id = ?", recorded);
        }
    }

    private static String person(UUID id, String email, String status) {
        return "INSERT INTO people.person(id,version,first_name,last_name,normalized_name,birth_date,residence_country,email,identity_status) VALUES ('"
                + id + "',0,'Marko','Šarić','marko saric','1990-05-17','BA','" + email + "','" + status + "')";
    }
    private void mode(Connection c, boolean on) throws SQLException {
        try (var q = c.prepareStatement("SELECT set_config('ribolov.issuer', ?, true), set_config('ribolov.subject', ?, true),"
                + " set_config('ribolov.verified_email', ?, true), set_config('ribolov.self_registration', ?, true)")) {
            q.setString(1, ISSUER); q.setString(2, subject); q.setString(3, email); q.setString(4, on ? "on" : ""); q.execute();
        }
    }
    private void run(Connection c, String sql) throws SQLException { try (var q = c.createStatement()) { q.executeUpdate(sql); } }
    /** Rolls back, which also clears the transaction settings. */
    private void refused(Connection c, String sql) throws SQLException {
        assertThatThrownBy(() -> run(c, sql)).isInstanceOf(SQLException.class)
                .satisfies(e -> assertThat(((SQLException) e).getSQLState()).isEqualTo("42501"));
        c.rollback();
    }
    private int people() throws SQLException { return count("SELECT count(*) FROM people.person WHERE email = '" + email + "'"); }
    private SelfRegistration.Open open() { return new SelfRegistration.Open("Marko", "Šarić", LocalDate.of(1990, 5, 17), "BA", null); }
    private PortalAccounts.Caller caller(boolean verified) { return new PortalAccounts.Caller(ISSUER, subject, email, verified, "Marko Šarić"); }
    private void execute(String sql, Object... values) throws SQLException {
        try (var q = owner.prepareStatement(sql)) { for (int i = 0; i < values.length; i++) q.setObject(i + 1, values[i]); q.executeUpdate(); }
    }
    private int count(String sql) throws SQLException {
        try (var q = owner.createStatement(); var rows = q.executeQuery(sql)) { rows.next(); return rows.getInt(1); }
    }
}