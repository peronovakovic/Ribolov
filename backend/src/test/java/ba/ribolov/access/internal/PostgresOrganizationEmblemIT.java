package ba.ribolov.access.internal;

import ba.ribolov.access.internal.administration.*;
import ba.ribolov.access.internal.application.AccessContextService;
import ba.ribolov.organizations.api.OrganizationManagement;
import java.sql.*;
import java.time.Instant;
import java.util.*;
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
class PostgresOrganizationEmblemIT {
    private static final String ISSUER = "https://identity.example.test";
    private static final byte[] PNG = Base64.getDecoder().decode(
            "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mNkYAAAAAYAAjCB0C8AAAAASUVORK5CYII=");
    @Autowired AdministrationService service;
    @Autowired AccessContextService contexts;
    @Autowired TransactionTemplate transactions;
    @Autowired DataSource runtime;
    private Connection owner;
    private final List<UUID> users = new ArrayList<>(), organizations = new ArrayList<>();
    private UUID admin, operator, foreignAdmin, a, b, aContext, operatorContext, bContext;

    @BeforeEach
    void fixtures() throws Exception {
        owner = DriverManager.getConnection(System.getenv("IT_DATABASE_URL"), System.getenv("IT_MIGRATION_USERNAME"), System.getenv("IT_MIGRATION_PASSWORD"));
        admin = user("Admin"); operator = user("Operater"); foreignAdmin = user("Drugi admin");
        a = organization("A"); b = organization("B");
        aContext = role(admin, a, "ASSOCIATION_ADMIN");
        operatorContext = role(operator, a, "OPERATOR");
        bContext = role(foreignAdmin, b, "ASSOCIATION_ADMIN");
    }

    @AfterEach
    void cleanup() throws Exception {
        if (owner == null) return;
        try {
            for (UUID id : organizations) execute("DELETE FROM organizations.organization_emblem WHERE organization_id = ?", id);
            for (UUID id : users) execute("DELETE FROM access.administration_event WHERE actor_id = ? OR target_user_id = ?", id, id);
            for (UUID id : users) execute("DELETE FROM access.role_assignment WHERE user_id = ?", id);
            for (UUID id : organizations) execute("DELETE FROM organizations.organization WHERE id = ?", id);
            for (UUID id : users) execute("DELETE FROM access.application_user WHERE id = ?", id);
        } finally { owner.close(); users.clear(); organizations.clear(); }
    }

    @Test
    void administratorSetsEmblemWithRuntimeAccountAndOnlyOwnPeopleSeeIt() {
        var view = service.changeEmblem(caller(admin), aContext, a, new OrganizationManagement.ChangeEmblem(0L, PNG), "Grb udruženja");
        assertThat(view.version()).isEqualTo(1L);
        assertThat(view.emblemUpdatedAt()).isNotNull();
        var shown = transactions.execute(status -> contexts.emblem(ISSUER, operator.toString(), operatorContext));
        assertThat(shown).hasValueSatisfying(emblem -> {
            assertThat(emblem.contentType()).isEqualTo("image/png");
            assertThat(emblem.content()).isEqualTo(PNG);
        });
        List<ba.ribolov.access.api.AccessContextView> available = transactions.execute(status -> contexts.available(ISSUER, operator.toString()));
        assertThat(available).singleElement().satisfies(context -> assertThat(context.organization().emblemUpdatedAt()).isNotNull());
        assertThatThrownBy(() -> transactions.execute(status -> contexts.emblem(ISSUER, foreignAdmin.toString(), operatorContext)))
                .isInstanceOf(AccessDeniedException.class);
        assertThatThrownBy(() -> service.changeEmblem(caller(foreignAdmin), bContext, a,
                new OrganizationManagement.ChangeEmblem(view.version(), null), "Tuđi grb")).isInstanceOf(AccessDeniedException.class);
        var removed = service.changeEmblem(caller(admin), aContext, a, new OrganizationManagement.ChangeEmblem(view.version(), null), "Uklanjanje");
        assertThat(removed.emblemUpdatedAt()).isNull();
        assertThat(service.events(caller(admin), aContext, 0).items()).extracting(AdminViews.Event::action)
                .containsOnly("EMBLEM_CHANGED").hasSize(2);
    }

    @Test
    void rowPoliciesHideAndProtectEmblemsOfOtherOrganizations() throws Exception {
        execute("INSERT INTO organizations.organization_emblem(organization_id, content_type, content, updated_at) VALUES (?, 'image/png', ?, CURRENT_TIMESTAMP)", a, PNG);
        try (var connection = runtime.getConnection()) {
            connection.setAutoCommit(false);
            identity(connection, operator, "", Instant.now());
            assertThat(count(connection, "SELECT count(*) FROM organizations.organization_emblem")).isEqualTo(1);
            connection.rollback();
            identity(connection, foreignAdmin, bContext.toString(), Instant.now());
            assertThat(count(connection, "SELECT count(*) FROM organizations.organization_emblem")).isZero();
            try (var q = connection.prepareStatement("INSERT INTO organizations.organization_emblem(organization_id, content_type, content, updated_at) VALUES (?, 'image/png', ?, CURRENT_TIMESTAMP)")) {
                q.setObject(1, a); q.setBytes(2, PNG); assertSqlState("42501", q::executeUpdate);
            }
            connection.rollback();
            identity(connection, operator, operatorContext.toString(), Instant.now());
            try (var q = connection.prepareStatement("UPDATE organizations.organization_emblem SET content_type = 'image/jpeg' WHERE organization_id = ?")) {
                q.setObject(1, a); assertThat(q.executeUpdate()).isZero();
            }
            connection.rollback();
            identity(connection, admin, aContext.toString(), Instant.now().minusSeconds(301));
            try (var q = connection.prepareStatement("DELETE FROM organizations.organization_emblem WHERE organization_id = ?")) {
                q.setObject(1, a); assertThat(q.executeUpdate()).isZero();
            }
            connection.rollback();
            identity(connection, admin, aContext.toString(), Instant.now());
            try (var q = connection.prepareStatement("UPDATE organizations.organization_emblem SET content = ? WHERE organization_id = ?")) {
                q.setBytes(1, new byte[262_145]); q.setObject(2, a); assertSqlState("23514", q::executeUpdate);
            }
            connection.rollback();
        }
    }

    private void identity(Connection c, UUID user, String context, Instant authTime) throws SQLException {
        try (var q = c.prepareStatement("SELECT set_config('ribolov.issuer', ?, true), set_config('ribolov.subject', ?, true),"
                + " set_config('ribolov.assignment_id', ?, true), set_config('ribolov.auth_time', ?, true)")) {
            q.setString(1, ISSUER); q.setString(2, user.toString()); q.setString(3, context); q.setString(4, Long.toString(authTime.getEpochSecond())); q.execute();
        }
    }
    private AdminCaller caller(UUID id) { return new AdminCaller(ISSUER, id.toString(), Instant.now()); }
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
