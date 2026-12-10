package ba.ribolov.people.internal;

import ba.ribolov.access.api.OneTimeLinks;
import ba.ribolov.access.api.OperationalAccess;
import ba.ribolov.access.api.PortalAccounts;
import ba.ribolov.access.api.Role;
import ba.ribolov.access.internal.application.AccessContextService;
import ba.ribolov.notifications.api.EmailDelivery;
import ba.ribolov.people.internal.application.AccountInvitationDelivery;
import ba.ribolov.people.internal.application.AccountLinking;
import ba.ribolov.people.internal.application.PersonRegistry;
import ba.ribolov.people.internal.domain.AccountLinkCode;
import ba.ribolov.people.model.VerificationMethod;
import jakarta.persistence.EntityNotFoundException;
import java.sql.*;
import java.time.Instant;
import java.time.LocalDate;
import java.util.*;
import java.util.concurrent.*;
import javax.sql.DataSource;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.test.context.ActiveProfiles;
import org.mockito.ArgumentCaptor;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

@SpringBootTest(properties = {
        "spring.datasource.url=${IT_DATABASE_URL}", "spring.datasource.username=${IT_DATABASE_USERNAME}",
        "spring.datasource.password=${IT_DATABASE_PASSWORD}", "spring.flyway.enabled=true",
        "spring.flyway.url=${IT_DATABASE_URL}", "spring.flyway.user=${IT_MIGRATION_USERNAME}",
        "spring.flyway.password=${IT_MIGRATION_PASSWORD}", "spring.jpa.hibernate.ddl-auto=validate",
        "ribolov.database.identity-context=true"
})
@ActiveProfiles("test")
class PostgresAccountLinkingIT {
    private static final String ISSUER = "https://identity.example.test";
    private static final String EMAIL = "marko@example.test";
    @Autowired PersonRegistry registry;
    @Autowired AccountLinking linking;
    @Autowired AccountInvitationDelivery delivery;
    @Autowired OneTimeLinks links;
    @Autowired AccessContextService contexts;
    @Autowired DataSource runtime;
    @MockitoBean EmailDelivery mail;
    private Connection owner;
    private final List<UUID> users = new ArrayList<>(), organizations = new ArrayList<>();
    private UUID operatorA, adminA, operatorB, a, b, operatorARole, adminARole, operatorBRole;
    private String recipient;

    @BeforeEach
    void fixtures() throws Exception {
        owner = DriverManager.getConnection(System.getenv("IT_DATABASE_URL"), System.getenv("IT_MIGRATION_USERNAME"), System.getenv("IT_MIGRATION_PASSWORD"));
        operatorA = user("Operater A"); adminA = user("Admin A"); operatorB = user("Operater B");
        a = organization("Udruženje A"); b = organization("Udruženje B");
        operatorARole = role(operatorA, a, "OPERATOR");
        adminARole = role(adminA, a, "ASSOCIATION_ADMIN");
        operatorBRole = role(operatorB, b, "OPERATOR");
        recipient = "recipient-" + UUID.randomUUID();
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
                    execute("DELETE FROM people.account_link_code WHERE invitation_id IN (SELECT id FROM people.account_invitation WHERE person_id = ?)", person);
                    execute("DELETE FROM people.account_invitation WHERE person_id = ?", person);
                    execute("DELETE FROM people.person_account WHERE person_id = ?", person);
                    execute("DELETE FROM people.identity_verification WHERE person_id = ?", person);
                    execute("DELETE FROM people.person_registration WHERE person_id = ?", person);
                    execute("DELETE FROM people.person WHERE id = ?", person);
                }
            }
            execute("DELETE FROM access.role_assignment WHERE user_id IN (SELECT id FROM access.application_user WHERE issuer = ? AND subject = ?)", ISSUER, recipient);
            for (UUID id : users) execute("DELETE FROM access.role_assignment WHERE user_id = ?", id);
            for (UUID id : organizations) execute("DELETE FROM organizations.organization WHERE id = ?", id);
            for (UUID id : users) execute("DELETE FROM access.application_user WHERE id = ?", id);
            execute("DELETE FROM access.application_user WHERE issuer = ? AND subject = ?", ISSUER, recipient);
        } finally { owner.close(); users.clear(); organizations.clear(); }
    }

    @Test
    void invitationDeliveryAndAcceptanceWorkWithRuntimeAccount() throws Exception {
        var invited = invitedPerson("Marko", "Šarić", EMAIL);
        UUID person = invited.person().id();
        String token = links.token("account-link", invited.invitation().id());
        assertThat(delivery.deliverNext()).isTrue();
        verify(mail).send(eq(EMAIL), anyString(), contains("#account=" + token));
        assertThat(registry.get(staff(operatorA), operatorARole, person).invitation().sentAt()).isNotNull();

        var preview = linking.preview(recipient(EMAIL), token);
        assertThat(preview.organization()).isEqualTo("Udruženje A");
        assertThat(preview.lastName()).isEqualTo("Šarić");
        assertThat(count(owner, "SELECT count(*) FROM access.application_user WHERE subject = '" + recipient + "'")).as("Preview creates nothing").isZero();

        String code = sendCode(recipient(EMAIL), token);
        assertThat(count(owner, "SELECT count(*) FROM people.account_link_code WHERE code_hash = '" + code + "'")).as("Only a digest is stored").isZero();
        assertThatThrownBy(() -> linking.accept(recipient(EMAIL), token, wrong(code))).isInstanceOf(AccountLinking.WrongCode.class);
        assertThat(count(owner, "SELECT attempts FROM people.account_link_code WHERE invitation_id = '" + invited.invitation().id() + "'"))
                .as("A wrong attempt is kept although the request failed").isEqualTo(1);
        assertThat(count(owner, "SELECT count(*) FROM access.application_user WHERE subject = '" + recipient + "'")).isZero();
        assertThat(linking.accept(recipient(EMAIL), token, code).firstName()).isEqualTo("Marko");
        assertThat(count(owner, "SELECT count(*) FROM access.role_assignment r JOIN access.application_user u ON u.id = r.user_id"
                + " WHERE u.subject = '" + recipient + "' AND r.role = 'ANGLER' AND r.organization_id IS NULL")).isEqualTo(1);
        assertThat(count(owner, "SELECT count(*) FROM people.person_account WHERE person_id = '" + person + "' AND ended_at IS NULL")).isEqualTo(1);
        assertThat(contexts.available(ISSUER, recipient)).singleElement().satisfies(context -> assertThat(context.role()).isEqualTo(Role.ANGLER));
        assertThatThrownBy(() -> linking.accept(recipient(EMAIL), token, code)).isInstanceOf(IllegalStateException.class);

        var details = registry.get(staff(operatorA), operatorARole, person);
        assertThat(details.account()).isNotNull();
        assertThat(details.invitation().status()).isEqualTo("ACCEPTED");
        // The administrator's audit includes the acceptance without exposing the person's account.
        var events = registry.events(staff(adminA), adminARole, person, 0).items();
        assertThat(events).extracting(PersonRegistry.EventView::action)
                .containsExactlyInAnyOrder("PERSON_REGISTERED", "IDENTITY_VERIFIED", "ACCOUNT_INVITED", "ACCOUNT_LINKED");
        assertThat(events).filteredOn(event -> event.action().equals("ACCOUNT_LINKED")).singleElement()
                .satisfies(event -> { assertThat(event.actor()).isNull(); assertThat(event.actorRole()).isEqualTo(Role.ANGLER); });
        assertThat(events).filteredOn(event -> event.action().equals("ACCOUNT_INVITED")).singleElement()
                .satisfies(event -> assertThat(event.actor()).isEqualTo("Operater A"));

        assertThatThrownBy(() -> linking.unlink(staff(operatorA), operatorARole, person, new AccountLinking.Unlink(details.account().version(), "Pogrešan nalog")))
                .isInstanceOf(AccessDeniedException.class);
        assertThat(linking.unlink(staff(adminA), adminARole, person, new AccountLinking.Unlink(details.account().version(), "Pogrešan nalog")).account()).isNull();
        assertThat(count(owner, "SELECT count(*) FROM people.person_account WHERE person_id = '" + person + "' AND ended_at IS NOT NULL")).isEqualTo(1);
        assertThat(contexts.available(ISSUER, recipient)).as("The account itself stays").hasSize(1);
    }

    @Test
    void wrongAddressExpiredInvitationAndWithdrawnAuthorCannotConnect() throws Exception {
        var invited = invitedPerson("Marko", "Šarić", EMAIL);
        String token = links.token("account-link", invited.invitation().id());
        assertThatThrownBy(() -> linking.accept(recipient("drugi@example.test"), token, "123456")).isInstanceOf(EntityNotFoundException.class);
        assertThatThrownBy(() -> linking.sendCode(recipient("drugi@example.test"), token)).isInstanceOf(EntityNotFoundException.class);
        assertThatThrownBy(() -> linking.preview(recipient("drugi@example.test"), token)).isInstanceOf(EntityNotFoundException.class);
        execute("UPDATE access.role_assignment SET revoked_at = CURRENT_TIMESTAMP WHERE id = ?", operatorARole);
        assertThatThrownBy(() -> linking.sendCode(recipient(EMAIL), token)).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> linking.accept(recipient(EMAIL), token, "123456")).isInstanceOf(IllegalStateException.class);
        assertThat(delivery.deliverNext()).isTrue();
        verifyNoInteractions(mail);
        execute("UPDATE access.role_assignment SET revoked_at = NULL WHERE id = ?", operatorARole);
        execute("UPDATE people.account_invitation SET created_at = CURRENT_TIMESTAMP - interval '49 hours', expires_at = CURRENT_TIMESTAMP - interval '1 hour' WHERE id = ?",
                invited.invitation().id());
        assertThatThrownBy(() -> linking.accept(recipient(EMAIL), token, "123456")).isInstanceOf(IllegalStateException.class);
        assertThat(count(owner, "SELECT count(*) FROM access.application_user WHERE subject = '" + recipient + "'")).isZero();
        assertThat(count(owner, "SELECT count(*) FROM people.person_account WHERE person_id = '" + invited.person().id() + "'")).isZero();
        // Staff of another association neither see nor revoke the invitation.
        assertThatThrownBy(() -> linking.revokeInvitation(staff(operatorB), operatorBRole, invited.person().id(), invited.invitation().id(),
                new AccountLinking.Change(invited.invitation().version()))).isInstanceOf(EntityNotFoundException.class);
        // The expired invitation is closed when a new one is issued.
        var again = linking.invite(staff(operatorA), operatorARole, invited.person().id(), new AccountLinking.Invite(invited.person().version(), EMAIL));
        assertThat(again.invitation().status()).isEqualTo("PENDING");
        assertThat(count(owner, "SELECT count(*) FROM people.account_invitation WHERE person_id = '" + invited.person().id() + "' AND revoked_at IS NOT NULL")).isEqualTo(1);
    }

    @Test
    void onlyOneConcurrentAcceptanceSucceeds() throws Exception {
        var invited = invitedPerson("Marko", "Šarić", EMAIL);
        String token = links.token("account-link", invited.invitation().id());
        String code = sendCode(recipient(EMAIL), token);
        var start = new CountDownLatch(1);
        try (var pool = Executors.newFixedThreadPool(2)) {
            Callable<Boolean> accept = () -> {
                start.await();
                try { linking.accept(recipient(EMAIL), token, code); return true; } catch (IllegalStateException rejected) { return false; }
            };
            var one = pool.submit(accept);
            var two = pool.submit(accept);
            start.countDown();
            assertThat(List.of(one.get(20, TimeUnit.SECONDS), two.get(20, TimeUnit.SECONDS))).containsExactlyInAnyOrder(true, false);
        }
        assertThat(count(owner, "SELECT count(*) FROM people.person_account WHERE person_id = '" + invited.person().id() + "'")).isEqualTo(1);
        assertThat(count(owner, "SELECT count(*) FROM people.person_event WHERE action = 'ACCOUNT_LINKED' AND person_id = '" + invited.person().id() + "'")).isEqualTo(1);
        assertThat(count(owner, "SELECT count(*) FROM access.application_user WHERE subject = '" + recipient + "'")).isEqualTo(1);
    }

    @Test
    void existingAccountIsReusedAndDeactivatedAccountIsNotRevived() throws Exception {
        // A member of staff elsewhere who is also an angler keeps one account for both.
        UUID existing = UUID.randomUUID();
        execute("INSERT INTO access.application_user(id,issuer,subject,display_name,active) VALUES (?,?,?,'Postojeći nalog',true)", existing, ISSUER, recipient);
        execute("INSERT INTO access.role_assignment(id,user_id,organization_id,role,valid_from) VALUES (?,?,?,'OPERATOR',CURRENT_TIMESTAMP - interval '1 hour')",
                UUID.randomUUID(), existing, b);
        var invited = invitedPerson("Marko", "Šarić", EMAIL);
        String token = links.token("account-link", invited.invitation().id());
        linking.accept(recipient(EMAIL), token, sendCode(recipient(EMAIL), token));
        assertThat(count(owner, "SELECT count(*) FROM access.application_user WHERE subject = '" + recipient + "'")).isEqualTo(1);
        assertThat(count(owner, "SELECT count(*) FROM people.person_account WHERE user_id = '" + existing + "' AND ended_at IS NULL")).isEqualTo(1);
        assertThat(contexts.available(ISSUER, recipient)).extracting(context -> context.role()).containsExactlyInAnyOrder(Role.OPERATOR, Role.ANGLER);
        // The same account cannot represent a second person. The failed attempt leaves the code unused.
        var second = invitedPerson("Marko", "Šarić-Ilić", EMAIL);
        String secondToken = links.token("account-link", second.invitation().id());
        String secondCode = sendCode(recipient(EMAIL), secondToken);
        assertThatThrownBy(() -> linking.accept(recipient(EMAIL), secondToken, secondCode)).isInstanceOf(IllegalStateException.class);

        execute("UPDATE people.person_account SET ended_at = CURRENT_TIMESTAMP WHERE user_id = ?", existing);
        execute("UPDATE access.application_user SET active = false WHERE id = ?", existing);
        assertThatThrownBy(() -> linking.accept(recipient(EMAIL), secondToken, secondCode)).isInstanceOf(AccessDeniedException.class);
        assertThat(count(owner, "SELECT count(*) FROM access.application_user WHERE subject = '" + recipient + "' AND NOT active")).isEqualTo(1);
        assertThat(count(owner, "SELECT count(*) FROM people.person_account WHERE person_id = '" + second.person().id() + "'")).isZero();
    }

    @Test
    void rowPoliciesHideLinksAndRejectUnauthorizedChanges() throws Exception {
        var invited = invitedPerson("Marko", "Šarić", EMAIL);
        UUID person = invited.person().id(), invitation = invited.invitation().id();
        UUID other = registry.register(staff(operatorA), operatorARole, new PersonRegistry.Register("Ana", "Marić", LocalDate.of(1988, 1, 1), "BA", null, null, true)).person().id();
        String hash = links.digest(links.token("account-link", invitation));
        String wrongHash = links.digest(links.token("account-link", UUID.randomUUID()));
        UUID codeId = UUID.randomUUID();

        try (var connection = runtime.getConnection()) {
            connection.setAutoCommit(false);
            // A signed-in user without a valid invitation sees nothing and cannot create an account or a role for themselves.
            for (String[] attempt : new String[][] {{null, null}, {wrongHash, EMAIL}, {hash, "drugi@example.test"}}) {
                recipientContext(connection, attempt[0], attempt[1], Instant.now());
                assertThat(count(connection, "SELECT count(*) FROM people.account_invitation")).isZero();
                assertThat(count(connection, "SELECT count(*) FROM people.person")).isZero();
                try (var q = connection.createStatement()) { assertSqlState("42501", () -> q.executeUpdate(ownAccount(UUID.randomUUID()))); }
                connection.rollback();
            }
            // The recipient sees exactly the invitation, the invited person and the inviting association,
            // also with an older login: the code sent by e-mail protects connecting.
            recipientContext(connection, hash, EMAIL, Instant.now().minusSeconds(3600));
            assertThat(count(connection, "SELECT count(*) FROM people.account_invitation")).isEqualTo(1);
            assertThat(count(connection, "SELECT count(*) FROM people.person")).isEqualTo(1);
            assertThat(count(connection, "SELECT count(*) FROM people.person WHERE id = '" + other + "'")).isZero();
            assertThat(count(connection, "SELECT count(*) FROM organizations.organization")).isEqualTo(1);
            assertThat(count(connection, "SELECT count(*) FROM people.identity_verification")).isZero();
            assertThat(count(connection, "SELECT count(*) FROM people.person_event")).isZero();
            connection.rollback();

            // Codes: only for the recipient's own identity, at most one a minute, and only with the digest of the entered code.
            execute("INSERT INTO people.account_link_code(id,invitation_id,issuer,subject,code_hash,created_at,expires_at)"
                    + " VALUES (?,?,?,?,?,CURRENT_TIMESTAMP,CURRENT_TIMESTAMP + interval '10 minutes')",
                    codeId, invitation, ISSUER, recipient, AccountLinkCode.hash(codeId, "123456"));
            String codeHash = AccountLinkCode.hash(codeId, "123456");
            recipientContext(connection, hash, EMAIL, Instant.now());
            assertThat(count(connection, "SELECT count(*) FROM people.account_link_code")).isEqualTo(1);
            try (var q = connection.createStatement()) {
                assertSqlState("42501", () -> q.executeUpdate(ownAccount(UUID.randomUUID())));
            }
            connection.rollback();
            for (String forbidden : List.of(
                    newCode(invitation, "netko-drugi", "CURRENT_TIMESTAMP"),
                    newCode(invitation, recipient, "CURRENT_TIMESTAMP"),
                    "UPDATE people.account_link_code SET attempts = attempts + 2",
                    "UPDATE people.account_link_code SET used_at = CURRENT_TIMESTAMP",
                    "UPDATE people.account_link_code SET code_hash = 'x'",
                    "DELETE FROM people.account_link_code")) {
                recipientContext(connection, hash, EMAIL, Instant.now());
                try (var q = connection.createStatement()) { assertSqlState("42501", () -> q.executeUpdate(forbidden)); }
                connection.rollback();
            }
            recipientContext(connection, hash, EMAIL, Instant.now());
            try (var q = connection.createStatement()) {
                assertThat(q.executeUpdate("UPDATE people.account_link_code SET attempts = attempts + 1")).isEqualTo(1);
            }
            connection.rollback();
            // Another identity with the same address sees no code of the recipient.
            try (var q = connection.prepareStatement("SELECT set_config('ribolov.issuer', ?, true), set_config('ribolov.subject', 'netko-drugi', true),"
                    + " set_config('ribolov.verified_email', ?, true), set_config('ribolov.account_invitation_hash', ?, true)")) {
                q.setString(1, ISSUER); q.setString(2, EMAIL); q.setString(3, hash); q.execute();
            }
            assertThat(count(connection, "SELECT count(*) FROM people.account_link_code")).isZero();
            connection.rollback();

            // With a valid invitation and a confirmed code the recipient may create only their own account, only the angler role and only this link.
            UUID created = UUID.randomUUID();
            for (String forbidden : List.of(
                    "INSERT INTO access.application_user(id,issuer,subject,display_name,active) VALUES ('" + UUID.randomUUID() + "','" + ISSUER + "','netko-drugi','Tuđi',true)",
                    "INSERT INTO access.role_assignment(id,user_id,organization_id,role,valid_from) VALUES ('" + UUID.randomUUID() + "','" + created + "','" + a + "','OPERATOR',CURRENT_TIMESTAMP)",
                    "INSERT INTO access.role_assignment(id,user_id,role,valid_from) VALUES ('" + UUID.randomUUID() + "','" + operatorA + "','ANGLER',CURRENT_TIMESTAMP)",
                    "INSERT INTO access.role_assignment(id,user_id,role,valid_from) VALUES ('" + UUID.randomUUID() + "','" + created + "','SYSTEM_ADMIN',CURRENT_TIMESTAMP)",
                    "INSERT INTO people.person_account(id,person_id,user_id,linked_at) VALUES ('" + UUID.randomUUID() + "','" + other + "','" + created + "',CURRENT_TIMESTAMP)",
                    "INSERT INTO people.person_account(id,person_id,user_id,linked_at) VALUES ('" + UUID.randomUUID() + "','" + person + "','" + operatorA + "',CURRENT_TIMESTAMP)",
                    "UPDATE people.account_invitation SET revoked_at = CURRENT_TIMESTAMP WHERE id = '" + invitation + "'",
                    "UPDATE people.account_invitation SET accepted_at = CURRENT_TIMESTAMP WHERE id = '" + invitation + "'",
                    "UPDATE people.account_invitation SET sent_at = CURRENT_TIMESTAMP WHERE id = '" + invitation + "'",
                    "UPDATE people.account_invitation SET email = 'drugi@example.test' WHERE id = '" + invitation + "'",
                    "DELETE FROM people.account_invitation")) {
                recipientContext(connection, hash, EMAIL, Instant.now());
                confirmCode(connection, codeHash);
                try (var q = connection.createStatement()) {
                    assertThat(q.executeUpdate(ownAccount(created))).isEqualTo(1);
                    assertSqlState("42501", () -> q.executeUpdate(forbidden));
                }
                connection.rollback();
            }
            recipientContext(connection, hash, EMAIL, Instant.now());
            confirmCode(connection, codeHash);
            try (var q = connection.createStatement()) {
                assertThat(q.executeUpdate(ownAccount(created))).isEqualTo(1);
                assertThat(q.executeUpdate("INSERT INTO access.role_assignment(id,user_id,role,valid_from) VALUES ('" + UUID.randomUUID() + "','" + created + "','ANGLER',CURRENT_TIMESTAMP)")).isEqualTo(1);
                assertThat(q.executeUpdate("INSERT INTO people.person_account(id,person_id,user_id,linked_at) VALUES ('" + UUID.randomUUID() + "','" + person + "','" + created + "',CURRENT_TIMESTAMP)")).isEqualTo(1);
            }
            connection.rollback();

            // The delivery worker reads the queue but can neither accept nor revoke, and sees a person only for the row it sends.
            worker(connection, null);
            assertThat(count(connection, "SELECT count(*) FROM people.account_invitation")).isGreaterThanOrEqualTo(1);
            assertThat(count(connection, "SELECT count(*) FROM people.person")).isZero();
            try (var q = connection.createStatement()) {
                assertSqlState("42501", () -> q.executeUpdate("UPDATE people.account_invitation SET revoked_at = CURRENT_TIMESTAMP WHERE id = '" + invitation + "'"));
            }
            connection.rollback();
            worker(connection, invitation);
            assertThat(count(connection, "SELECT count(*) FROM people.person")).isEqualTo(1);
            try (var q = connection.createStatement()) {
                assertThat(q.executeUpdate("UPDATE people.account_invitation SET attempts = attempts + 1 WHERE id = '" + invitation + "'")).isEqualTo(1);
            }
            connection.rollback();

            // Staff of another association see nothing; own staff cannot connect an account on a person's behalf.
            operational(connection, operatorB, operatorBRole);
            assertThat(count(connection, "SELECT count(*) FROM people.account_invitation")).isZero();
            connection.rollback();
            operational(connection, operatorA, operatorARole);
            assertThat(count(connection, "SELECT count(*) FROM people.account_invitation")).isEqualTo(1);
            for (String forbidden : List.of(
                    "INSERT INTO people.person_account(id,person_id,user_id,linked_at) VALUES ('" + UUID.randomUUID() + "','" + person + "','" + operatorA + "',CURRENT_TIMESTAMP)",
                    "UPDATE people.account_invitation SET accepted_at = CURRENT_TIMESTAMP WHERE id = '" + invitation + "'",
                    "UPDATE people.account_invitation SET sent_at = CURRENT_TIMESTAMP WHERE id = '" + invitation + "'")) {
                try (var q = connection.createStatement()) { assertSqlState("42501", () -> q.executeUpdate(forbidden)); }
                connection.rollback();
                operational(connection, operatorA, operatorARole);
            }
            connection.rollback();
        }

        // Only the association administrator ends a link, and an ended link cannot be reopened.
        execute("DELETE FROM people.account_link_code WHERE id = ?", codeId);
        String token = links.token("account-link", invitation);
        linking.accept(recipient(EMAIL), token, sendCode(recipient(EMAIL), token));
        try (var connection = runtime.getConnection()) {
            connection.setAutoCommit(false);
            operational(connection, operatorA, operatorARole);
            try (var q = connection.createStatement()) {
                assertThat(q.executeUpdate("UPDATE people.person_account SET ended_at = CURRENT_TIMESTAMP + interval '1 second' WHERE person_id = '" + person + "'")).isZero();
            }
            connection.rollback();
            operational(connection, adminA, adminARole);
            try (var q = connection.createStatement()) {
                assertThat(q.executeUpdate("UPDATE people.person_account SET ended_at = CURRENT_TIMESTAMP + interval '1 second' WHERE person_id = '" + person + "'")).isEqualTo(1);
                assertSqlState("42501", () -> q.executeUpdate("UPDATE people.person_account SET ended_at = NULL WHERE person_id = '" + person + "'"));
            }
            connection.rollback();
            operational(connection, adminA, adminARole);
            try (var q = connection.createStatement()) {
                assertSqlState("42501", () -> q.executeUpdate("UPDATE people.person_account SET user_id = '" + operatorA + "' WHERE person_id = '" + person + "'"));
            }
            connection.rollback();
        }
        assertSqlState("23505", () -> execute("INSERT INTO people.person_account(id,person_id,user_id,linked_at) VALUES (?,?,?,CURRENT_TIMESTAMP)", UUID.randomUUID(), person, operatorB));
    }

    private PersonRegistry.Details invitedPerson(String firstName, String lastName, String email) {
        var created = registry.register(staff(operatorA), operatorARole, new PersonRegistry.Register(firstName, lastName, LocalDate.of(1990, 5, 17), "BA", null, null, true));
        var verified = registry.verifyIdentity(staff(operatorA), operatorARole, created.person().id(),
                new PersonRegistry.Verify(created.person().version(), VerificationMethod.ID_CARD, null));
        return linking.invite(staff(operatorA), operatorARole, verified.person().id(), new AccountLinking.Invite(verified.person().version(), email));
    }
    /** The local account row a recipient would create for their own verified identity. */
    private String ownAccount(UUID id) {
        return "INSERT INTO access.application_user(id,issuer,subject,display_name,active) VALUES ('" + id + "','" + ISSUER + "','" + recipient + "','Novi',true)";
    }
    private OperationalAccess.Caller staff(UUID id) { return new OperationalAccess.Caller(ISSUER, id.toString()); }
    private PortalAccounts.Caller recipient(String email) { return new PortalAccounts.Caller(ISSUER, recipient, email, true, "Marko Šarić"); }
    /** Asks for a code through the application and reads it from the message that would be sent. */
    private String sendCode(PortalAccounts.Caller caller, String token) {
        clearInvocations(mail);
        linking.sendCode(caller, token);
        var text = ArgumentCaptor.forClass(String.class);
        verify(mail).send(anyString(), eq("Kod za povezivanje naloga"), text.capture());
        var match = java.util.regex.Pattern.compile("\\b([0-9]{6})\\b").matcher(text.getValue());
        assertThat(match.find()).isTrue();
        return match.group(1);
    }
    private static String wrong(String code) { return code.equals("000000") ? "000001" : "000000"; }
    private String newCode(UUID invitation, String subject, String createdAt) {
        UUID id = UUID.randomUUID();
        return "INSERT INTO people.account_link_code(id,invitation_id,issuer,subject,code_hash,created_at,expires_at) VALUES ('" + id + "','"
                + invitation + "','" + ISSUER + "','" + subject + "','" + AccountLinkCode.hash(id, "654321") + "'," + createdAt + "," + createdAt + " + interval '10 minutes')";
    }
    /** What the application does after comparing the entered code: the database checks the digest again. */
    private void confirmCode(Connection c, String codeHash) throws SQLException {
        try (var q = c.prepareStatement("SELECT set_config('ribolov.account_link_code_hash', ?, true)")) { q.setString(1, codeHash); q.execute(); }
        try (var q = c.createStatement()) { assertThat(q.executeUpdate("UPDATE people.account_link_code SET used_at = CURRENT_TIMESTAMP")).isEqualTo(1); }
    }
    private void recipientContext(Connection c, String hash, String email, Instant authTime) throws SQLException {
        try (var q = c.prepareStatement("SELECT set_config('ribolov.issuer', ?, true), set_config('ribolov.subject', ?, true),"
                + " set_config('ribolov.auth_time', ?, true), set_config('ribolov.verified_email', ?, true), set_config('ribolov.account_invitation_hash', ?, true)")) {
            q.setString(1, ISSUER); q.setString(2, recipient); q.setString(3, Long.toString(authTime.getEpochSecond()));
            q.setString(4, email == null ? "" : email); q.setString(5, hash == null ? "" : hash); q.execute();
        }
    }
    private void worker(Connection c, UUID invitation) throws SQLException {
        try (var q = c.prepareStatement("SELECT set_config('ribolov.account_invitation_worker', 'true', true), set_config('ribolov.delivery_account_invitation_id', ?, true)")) {
            q.setString(1, invitation == null ? "" : invitation.toString()); q.execute();
        }
    }
    private void operational(Connection c, UUID user, UUID assignment) throws SQLException {
        try (var q = c.prepareStatement("SELECT set_config('ribolov.issuer', ?, true), set_config('ribolov.subject', ?, true),"
                + " set_config('ribolov.operation_assignment_id', ?, true)")) {
            q.setString(1, ISSUER); q.setString(2, user.toString()); q.setString(3, assignment.toString()); q.execute();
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
