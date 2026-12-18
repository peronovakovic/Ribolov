package ba.ribolov.profile.internal;

import ba.ribolov.access.api.PortalAccounts;
import java.sql.*;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.*;
import javax.sql.DataSource;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.test.context.ActiveProfiles;
import static org.assertj.core.api.Assertions.*;

/** The personal profile through the runtime account and its row policies. */
@SpringBootTest(properties = {
        "spring.datasource.url=${IT_DATABASE_URL}", "spring.datasource.username=${IT_DATABASE_USERNAME}",
        "spring.datasource.password=${IT_DATABASE_PASSWORD}", "spring.flyway.enabled=true",
        "spring.flyway.url=${IT_DATABASE_URL}", "spring.flyway.user=${IT_MIGRATION_USERNAME}",
        "spring.flyway.password=${IT_MIGRATION_PASSWORD}", "spring.jpa.hibernate.ddl-auto=validate",
        "ribolov.database.identity-context=true"
})
@ActiveProfiles("test")
class PostgresProfileIT {
    private static final String ISSUER = "https://identity.example.test";
    private static final LocalDate TODAY = LocalDate.now(ZoneId.of("Europe/Sarajevo"));
    private static final String PNG = "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mNkYAAAAAYAAjCB0C8AAAAASUVORK5CYII=";
    @Autowired OwnProfile profiles;
    @Autowired DataSource runtime;
    private Connection owner;
    private final List<UUID> users = new ArrayList<>(), organizations = new ArrayList<>(), people = new ArrayList<>();
    private UUID member, guest, inactive, staff, a, b, person;
    private String tag;

    @BeforeEach
    void fixtures() throws Exception {
        owner = DriverManager.getConnection(System.getenv("IT_DATABASE_URL"), System.getenv("IT_MIGRATION_USERNAME"), System.getenv("IT_MIGRATION_PASSWORD"));
        tag = UUID.randomUUID().toString().substring(0, 8);
        member = user("Nalog člana", true); guest = user("Gost", true); inactive = user("Ugašen", false);
        UUID staffUser = user("Admin", true);
        a = organization("Profil A " + tag); b = organization("Profil B " + tag);
        staff = role(staffUser, a, "ASSOCIATION_ADMIN");
        UUID staffB = role(staffUser, b, "ASSOCIATION_ADMIN");
        person = UUID.randomUUID(); people.add(person);
        execute("INSERT INTO people.person(id,first_name,last_name,normalized_name,birth_date,residence_country,identity_status)"
                + " VALUES (?,'Marko','Profilić',?,DATE '1985-03-12','BA','VERIFIED')", person, "marko profilic " + tag);
        for (UUID[] keeper : new UUID[][] {{a, staff}, {b, staffB}})
            execute("INSERT INTO people.person_registration(id,person_id,organization_id,registered_by_id,registered_at) VALUES (?,?,?,?,CURRENT_TIMESTAMP)",
                    UUID.randomUUID(), person, keeper[0], keeper[1]);
        execute("INSERT INTO people.person_account(id,person_id,user_id,linked_at) VALUES (?,?,?,CURRENT_TIMESTAMP)", UUID.randomUUID(), person, member);
        // A member of A this year; in B only last year.
        membership(a, staff, TODAY.withDayOfYear(1), TODAY.withDayOfYear(1).plusYears(1));
        membership(b, staffB, TODAY.withDayOfYear(1).minusYears(1), TODAY.withDayOfYear(1));
    }

    @AfterEach
    void cleanup() throws Exception {
        if (owner == null) return;
        try {
            for (UUID id : organizations) {
                execute("DELETE FROM posts.post_media WHERE post_id IN (SELECT id FROM posts.post WHERE organization_id = ?)", id);
                execute("DELETE FROM posts.post WHERE organization_id = ?", id);
            }
            for (UUID id : users) execute("DELETE FROM access.account_photo WHERE user_id = ?", id);
            for (UUID id : people) {
                execute("DELETE FROM membership.membership WHERE person_id = ?", id);
                execute("DELETE FROM people.person_account WHERE person_id = ?", id);
                execute("DELETE FROM people.person_registration WHERE person_id = ?", id);
                execute("DELETE FROM people.person WHERE id = ?", id);
            }
            for (UUID id : organizations) {
                execute("DELETE FROM membership.membership_fee WHERE category_id IN (SELECT id FROM membership.membership_category WHERE organization_id = ?)", id);
                execute("DELETE FROM membership.membership_category WHERE organization_id = ?", id);
            }
            for (UUID id : users) execute("DELETE FROM access.role_assignment WHERE user_id = ?", id);
            for (UUID id : organizations) execute("DELETE FROM organizations.organization WHERE id = ?", id);
            for (UUID id : users) execute("DELETE FROM access.application_user WHERE id = ?", id);
            execute("DELETE FROM access.application_user WHERE issuer = ? AND display_name = ?", ISSUER, "Novi " + tag);
        } finally { owner.close(); users.clear(); organizations.clear(); people.clear(); }
    }

    @Test
    void aMemberSeesTheirPersonAndAssociationAndAGuestIsAGuest() throws Exception {
        var profile = profiles.profile(caller(member, "Ime iz prijave"));
        assertThat(profile.name()).isEqualTo("Marko Profilić");
        assertThat(profile.memberOf()).extracting(OwnProfile.Association::name).containsExactly("Profil A " + tag);
        assertThat(profile.photoUpdatedAt()).isNull();

        var guestProfile = profiles.profile(caller(guest, "Gost Stranac"));
        assertThat(guestProfile.name()).isEqualTo("Gost Stranac");
        assertThat(guestProfile.memberOf()).isEmpty();

        // The photo is the user's own: set, read back, never seen by another user, and removed.
        var withPhoto = profiles.changePhoto(caller(member, null), new OwnProfile.ChangePhoto(PNG));
        assertThat(withPhoto.photoUpdatedAt()).isNotNull();
        assertThat(profiles.photo(caller(member, null))).hasValueSatisfying(photo -> assertThat(photo.contentType()).isEqualTo("image/png"));
        assertThat(profiles.photo(caller(guest, null))).isEmpty();
        assertThatThrownBy(() -> profiles.changePhoto(caller(guest, null), new OwnProfile.ChangePhoto(Base64.getEncoder().encodeToString("<svg/>".getBytes()))))
                .isInstanceOf(IllegalArgumentException.class);
        assertThat(profiles.changePhoto(caller(member, null), new OwnProfile.ChangePhoto(null)).photoUpdatedAt()).isNull();

        // A user who signed in without a local account is a guest, and gets an account with no role for a photo.
        UUID fresh = UUID.randomUUID();
        var freshCaller = new PortalAccounts.Caller(ISSUER, fresh.toString(), null, false, "Novi " + tag);
        assertThat(profiles.profile(freshCaller).memberOf()).isEmpty();
        assertThat(profiles.changePhoto(freshCaller, new OwnProfile.ChangePhoto(PNG)).photoUpdatedAt()).isNotNull();
        assertThat(rows("SELECT count(*) FROM access.role_assignment r JOIN access.application_user u ON u.id = r.user_id WHERE u.subject = '" + fresh + "'")).isZero();
        execute("DELETE FROM access.account_photo WHERE user_id = (SELECT id FROM access.application_user WHERE subject = ?)", fresh.toString());

        // A deactivated account is never reopened by a photo.
        assertThatThrownBy(() -> profiles.changePhoto(caller(inactive, null), new OwnProfile.ChangePhoto(PNG))).isInstanceOf(AccessDeniedException.class);
    }

    @Test
    void anotherUserSeesTheMembershipsOfAnActiveUser() throws Exception {
        // Every signed-in user sees the memberships of an active user, with or without posts; a deactivated one shows none.
        assertThat(profiles.publicMemberships(caller(guest, null), member)).extracting(OwnProfile.Association::name).containsExactly("Profil A " + tag);
        execute("UPDATE access.application_user SET active = false WHERE id = ?", member);
        assertThat(profiles.publicMemberships(caller(guest, null), member)).isEmpty();
        execute("UPDATE access.application_user SET active = true WHERE id = ?", member);
        owner.setAutoCommit(false);
        UUID post = UUID.randomUUID();
        execute("INSERT INTO posts.post(id,author_id,author_name,organization_id,description,created_at) VALUES (?,?,'Marko',?,'Ulov',CURRENT_TIMESTAMP)", post, member, b);
        execute("INSERT INTO posts.post_media(id,post_id,position,kind,content_type,size_bytes,storage_key) VALUES (?,?,0,'IMAGE','image/png',68,?)",
                UUID.randomUUID(), post, UUID.randomUUID());
        owner.commit();
        owner.setAutoCommit(true);
        assertThat(profiles.publicMemberships(caller(guest, null), member)).extracting(OwnProfile.Association::name).containsExactly("Profil A " + tag);
        // A user who is no member is a guest.
        assertThat(profiles.publicMemberships(caller(member, null), guest)).isEmpty();
    }

    @Test
    void rowPoliciesShowOnlyTheUsersOwnProfileAndOnlyWithoutARole() throws Exception {
        execute("INSERT INTO access.account_photo(user_id,content_type,content,updated_at) VALUES (?,'image/png',?,CURRENT_TIMESTAMP)",
                member, Base64.getDecoder().decode(PNG));
        try (var connection = runtime.getConnection()) {
            connection.setAutoCommit(false);
            ownAccount(connection, member, "", true);
            assertThat(visible(connection)).containsExactly(1, 1, 2, 1);
            connection.rollback();
            // Another user sees nothing of it, and cannot write a photo for the member.
            ownAccount(connection, guest, "", true);
            assertThat(visible(connection)).containsOnly(0);
            try (var q = connection.prepareStatement("INSERT INTO access.account_photo(user_id,content_type,content,updated_at) VALUES (?,'image/png',?,CURRENT_TIMESTAMP)")) {
                q.setObject(1, member); q.setBytes(2, Base64.getDecoder().decode(PNG));
                assertThatThrownBy(q::executeUpdate).isInstanceOf(SQLException.class)
                        .satisfies(e -> assertThat(((SQLException) e).getSQLState()).isEqualTo("42501"));
            }
            connection.rollback();
            // Without the mode, or with a role selected, the profile policies do not apply.
            ownAccount(connection, member, "", false);
            assertThat(visible(connection)).containsOnly(0);
            connection.rollback();
            ownAccount(connection, member, staff.toString(), true);
            assertThat(rows(connection, "SELECT count(*) FROM access.account_photo")).isZero();
            connection.rollback();
        }
    }

    /** The photo, the person, the memberships and the association names visible to the connection. */
    private List<Integer> visible(Connection connection) throws SQLException {
        return List.of(rows(connection, "SELECT count(*) FROM access.account_photo"),
                rows(connection, "SELECT count(*) FROM people.person WHERE id = '" + person + "'"),
                rows(connection, "SELECT count(*) FROM membership.membership WHERE person_id = '" + person + "'"),
                rows(connection, "SELECT count(*) FROM organizations.organization WHERE id = '" + a + "'"));
    }
    private void ownAccount(Connection c, UUID user, String context, boolean mode) throws SQLException {
        try (var q = c.prepareStatement("SELECT set_config('ribolov.issuer', ?, true), set_config('ribolov.subject', ?, true),"
                + " set_config('ribolov.operation_assignment_id', ?, true), set_config('ribolov.own_account', ?, true)")) {
            q.setString(1, ISSUER); q.setString(2, user.toString()); q.setString(3, context); q.setString(4, mode ? "on" : ""); q.execute();
        }
    }
    private PortalAccounts.Caller caller(UUID user, String name) { return new PortalAccounts.Caller(ISSUER, user.toString(), null, false, name); }
    private void membership(UUID organization, UUID author, LocalDate from, LocalDate until) throws SQLException {
        UUID category = UUID.randomUUID(), fee = UUID.randomUUID();
        execute("INSERT INTO membership.membership_category(id,organization_id,name) VALUES (?,?,?)", category, organization, "Redovni " + UUID.randomUUID());
        execute("INSERT INTO membership.membership_fee(id,category_id,valid_from,amount,created_by_id,created_at) VALUES (?,?,?,50,?,CURRENT_TIMESTAMP)",
                fee, category, from, author);
        execute("INSERT INTO membership.membership(id,person_id,organization_id,category_id,fee_id,start_date,end_date,status,requested_by_id,requested_at)"
                + " VALUES (?,?,?,?,?,?,?,'APPROVED',?,CURRENT_TIMESTAMP)", UUID.randomUUID(), person, organization, category, fee, from, until, author);
    }
    private UUID user(String name, boolean active) throws SQLException {
        UUID id = UUID.randomUUID(); users.add(id);
        execute("INSERT INTO access.application_user(id,issuer,subject,display_name,active) VALUES (?,?,?,?,?)", id, ISSUER, id.toString(), name, active);
        return id;
    }
    private UUID organization(String name) throws SQLException {
        UUID id = UUID.randomUUID(); organizations.add(id);
        execute("INSERT INTO organizations.organization(id,name,type,status) VALUES (?,?,'ASSOCIATION','ACTIVE')", id, name); return id;
    }
    private UUID role(UUID user, UUID organization, String role) throws SQLException {
        UUID id = UUID.randomUUID();
        execute("INSERT INTO access.role_assignment(id,user_id,organization_id,role,valid_from) VALUES (?,?,?,?,CURRENT_TIMESTAMP - interval '400 days')",
                id, user, organization, role);
        return id;
    }
    private void execute(String sql, Object... values) throws SQLException {
        try (var q = owner.prepareStatement(sql)) { for (int i = 0; i < values.length; i++) q.setObject(i + 1, values[i]); q.executeUpdate(); }
    }
    private int rows(String sql) throws SQLException { return rows(owner, sql); }
    private int rows(Connection c, String sql) throws SQLException {
        try (var q = c.createStatement(); var r = q.executeQuery(sql)) { r.next(); return r.getInt(1); }
    }
}
