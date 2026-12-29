package ba.ribolov.billing.internal;

import ba.ribolov.access.api.OperationalAccess;
import ba.ribolov.billing.internal.application.FeeLedger;
import ba.ribolov.billing.internal.application.FeeLedger.Decide;
import ba.ribolov.billing.internal.application.FeeLedger.RecordPayment;
import ba.ribolov.billing.internal.application.FeeLedger.Reverse;
import ba.ribolov.billing.model.Obligation.State;
import ba.ribolov.membership.internal.application.MembershipCatalog;
import ba.ribolov.membership.internal.application.MembershipCatalog.CreateCategory;
import ba.ribolov.membership.internal.application.MembershipCatalog.SetFee;
import ba.ribolov.membership.internal.application.MembershipRegistry;
import ba.ribolov.membership.internal.application.MembershipRegistry.ChangeStatus;
import ba.ribolov.membership.internal.application.MembershipRegistry.Request;
import ba.ribolov.people.internal.application.PersonRegistry;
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
import static ba.ribolov.billing.model.Payment.Method.BANK_TRANSFER;
import static ba.ribolov.billing.model.Payment.Method.CASH;
import static ba.ribolov.membership.model.MembershipStatus.APPROVED;
import static org.assertj.core.api.Assertions.*;

@SpringBootTest(properties = {
        "spring.datasource.url=${IT_DATABASE_URL}", "spring.datasource.username=${IT_DATABASE_USERNAME}",
        "spring.datasource.password=${IT_DATABASE_PASSWORD}", "spring.flyway.enabled=true",
        "spring.flyway.url=${IT_DATABASE_URL}", "spring.flyway.user=${IT_MIGRATION_USERNAME}",
        "spring.flyway.password=${IT_MIGRATION_PASSWORD}", "spring.jpa.hibernate.ddl-auto=validate",
        "ribolov.database.identity-context=true"
})
@ActiveProfiles("test")
class PostgresBillingIT {
    private static final String ISSUER = "https://identity.example.test";
    private static final LocalDate TODAY = LocalDate.now(ZoneId.of("Europe/Sarajevo"));
    private static final LocalDate SEASON = LocalDate.of(2026, 1, 1);
    private static final List<String> TABLES = List.of("billing.obligation", "billing.payment");
    private static final String INSERT_PAYMENT = "INSERT INTO billing.payment(id,organization_id,obligation_id,method,amount,collected_on,reference,"
            + "operation_key,recorded_by_id,recorded_at) VALUES (?,?,?,?,?,?::date,?,?,?,CURRENT_TIMESTAMP)";
    @Autowired MembershipCatalog catalog;
    @Autowired MembershipRegistry registry;
    @Autowired FeeLedger ledger;
    @Autowired PersonRegistry people;
    @Autowired DataSource runtime;
    private Connection owner;
    private final List<UUID> users = new ArrayList<>(), organizations = new ArrayList<>();
    private UUID operatorA, adminA, adminB, operatorB, wardenA, sys, a, b;
    private UUID operatorARole, adminARole, adminBRole, operatorBRole, wardenARole, sysRole;

    @BeforeEach
    void fixtures() throws Exception {
        owner = DriverManager.getConnection(System.getenv("IT_DATABASE_URL"), System.getenv("IT_MIGRATION_USERNAME"), System.getenv("IT_MIGRATION_PASSWORD"));
        operatorA = user("Operater A"); adminA = user("Admin A"); adminB = user("Admin B"); operatorB = user("Operater B");
        wardenA = user("Čuvar A"); sys = user("System");
        a = organization("A", "ASSOCIATION"); b = organization("B", "ASSOCIATION");
        operatorARole = role(operatorA, a, "OPERATOR");
        adminARole = role(adminA, a, "ASSOCIATION_ADMIN");
        adminBRole = role(adminB, b, "ASSOCIATION_ADMIN");
        operatorBRole = role(operatorB, b, "OPERATOR");
        wardenARole = role(wardenA, a, "WARDEN");
        sysRole = role(sys, null, "SYSTEM_ADMIN");
    }
    @AfterEach
    void cleanup() throws Exception {
        if (owner == null) return;
        try {
            for (UUID organization : organizations) {
                execute("DELETE FROM billing.payment WHERE organization_id = ?", organization);
                execute("DELETE FROM billing.obligation WHERE organization_id = ?", organization);
                execute("DELETE FROM membership.membership_event WHERE organization_id = ?", organization);
                execute("DELETE FROM membership.membership WHERE organization_id = ?", organization);
                execute("DELETE FROM membership.association_member WHERE registration_id IN (SELECT id FROM people.person_registration WHERE organization_id = ?)", organization);
                execute("DELETE FROM membership.membership_fee WHERE category_id IN (SELECT id FROM membership.membership_category WHERE organization_id = ?)", organization);
                execute("DELETE FROM membership.membership_category WHERE organization_id = ?", organization);
            }
            for (UUID organization : organizations) {
                var persons = new ArrayList<UUID>();
                try (var q = owner.prepareStatement("SELECT person_id FROM people.person_registration WHERE organization_id = ?")) {
                    q.setObject(1, organization);
                    try (var rows = q.executeQuery()) { while (rows.next()) persons.add(rows.getObject(1, UUID.class)); }
                }
                for (UUID person : persons) {
                    execute("DELETE FROM people.person_event WHERE person_id = ?", person);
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
    void staffKeepFeesWithRuntimeAccountAndAssociationsAreIsolated() throws Exception {
        UUID regular = category(adminA, adminARole, "Redovni", "100", false);
        UUID honorary = category(adminA, adminARole, "Počasni", "40", true);
        UUID paid = approve(operatorA, operatorARole, person(operatorA, operatorARole, "Marko", "Šarić"), regular);
        assertThat(count(owner, "SELECT count(*) FROM billing.obligation WHERE id = '" + paid + "' AND amount = 100 AND organization_id = '" + a + "'")).isEqualTo(1);

        UUID key = UUID.randomUUID();
        var payment = new RecordPayment(CASH, "100", TODAY, "B-1/2026", "Šalter");
        var recorded = ledger.record(caller(operatorA), operatorARole, paid, key, payment);
        assertThat(recorded.details().obligation().state()).isEqualTo(State.SETTLED);
        assertThat(recorded.details().payments().get(0).recordedBy()).isEqualTo("Operater A");
        assertThat(ledger.record(caller(operatorA), operatorARole, paid, key, payment).repeated()).isTrue();
        assertThatThrownBy(() -> ledger.record(caller(adminA), adminARole, paid, UUID.randomUUID(), new RecordPayment(BANK_TRANSFER, "100", TODAY, "TX-1", null)))
                .isInstanceOf(IllegalStateException.class);
        var first = recorded.details().payments().get(0);
        assertThatThrownBy(() -> ledger.reverse(caller(operatorA), operatorARole, paid, first.id(), new Reverse(first.version(), "Greška")))
                .isInstanceOf(AccessDeniedException.class);
        var reversed = ledger.reverse(caller(adminA), adminARole, paid, first.id(), new Reverse(first.version(), "Pogrešan datum"));
        assertThat(reversed.obligation().state()).isEqualTo(State.UNSETTLED);
        assertThat(reversed.payments().get(0).reversedBy()).isEqualTo("Admin A");
        assertThat(ledger.record(caller(operatorA), operatorARole, paid, UUID.randomUUID(), new RecordPayment(CASH, "100", TODAY, "B-1/2026", null))
                .details().payments()).hasSize(2);

        UUID exempted = approve(adminA, adminARole, person(operatorA, operatorARole, "Ana", "Marić"), honorary);
        long version = ledger.get(caller(adminA), adminARole, exempted).obligation().version();
        assertThat(ledger.exempt(caller(adminA), adminARole, exempted, new Decide(version, "Počasni član")).obligation().state()).isEqualTo(State.EXEMPTED);
        UUID closed = approve(operatorA, operatorARole, person(operatorA, operatorARole, "Ivo", "Kovač"), regular);
        assertThatThrownBy(() -> ledger.exempt(caller(adminA), adminARole, closed, new Decide(0L, "Socijalni slučaj"))).isInstanceOf(IllegalStateException.class);
        assertThat(ledger.close(caller(adminA), adminARole, closed, new Decide(0L, "Istupanje")).obligation().state()).isEqualTo(State.CLOSED);
        assertThat(ledger.list(caller(operatorA), operatorARole, "", null, null, 0).items()).hasSize(3);
        assertThat(ledger.list(caller(operatorA), operatorARole, "", State.SETTLED, null, 0).items()).extracting(FeeLedger.View::id).containsExactly(paid);

        // Another association sees nothing and cannot touch anything; the system level and wardens have no access.
        assertThat(ledger.list(caller(adminB), adminBRole, "", null, null, 0).items()).isEmpty();
        assertThatThrownBy(() -> ledger.get(caller(adminB), adminBRole, paid)).isInstanceOf(EntityNotFoundException.class);
        assertThatThrownBy(() -> ledger.record(caller(operatorB), operatorBRole, closed, UUID.randomUUID(), payment)).isInstanceOf(EntityNotFoundException.class);
        assertThatThrownBy(() -> ledger.close(caller(adminB), adminBRole, paid, new Decide(0L, "Tuđe"))).isInstanceOf(EntityNotFoundException.class);
        assertThatThrownBy(() -> ledger.list(caller(sys), sysRole, "", null, null, 0)).isInstanceOf(AccessDeniedException.class);
        assertThatThrownBy(() -> ledger.list(caller(wardenA), wardenARole, "", null, null, 0)).isInstanceOf(AccessDeniedException.class);
        // An operation key is scoped to the association.
        UUID foreign = approve(operatorB, operatorBRole, person(operatorB, operatorBRole, "Petar", "Ilić"), category(adminB, adminBRole, "Redovni", "100", false));
        assertThat(ledger.record(caller(operatorB), operatorBRole, foreign, key, payment).repeated()).isFalse();
    }

    @Test
    void concurrentSubmissionsForOneObligationRecordOnePayment() throws Exception {
        UUID category = category(adminA, adminARole, "Redovni", "100", true);
        UUID twice = approve(operatorA, operatorARole, person(operatorA, operatorARole, "Marko", "Šarić"), category);
        UUID repeated = approve(operatorA, operatorARole, person(operatorA, operatorARole, "Ana", "Marić"), category);
        UUID raced = approve(operatorA, operatorARole, person(operatorA, operatorARole, "Ivo", "Kovač"), category);
        UUID key = UUID.randomUUID();
        var start = new CountDownLatch(1);
        try (var pool = Executors.newFixedThreadPool(2)) {
            // Two different submissions: one payment, the other is told that the fee is already paid.
            var one = pool.submit(attempt(start, () -> ledger.record(caller(operatorA), operatorARole, twice, UUID.randomUUID(), new RecordPayment(CASH, "100", TODAY, "B-1", null))));
            var two = pool.submit(attempt(start, () -> ledger.record(caller(adminA), adminARole, twice, UUID.randomUUID(), new RecordPayment(BANK_TRANSFER, "100", TODAY, "TX-1", null))));
            start.countDown();
            assertThat(List.of(one.get(30, TimeUnit.SECONDS), two.get(30, TimeUnit.SECONDS))).containsExactlyInAnyOrder(true, false);
        }
        var again = new CountDownLatch(1);
        try (var pool = Executors.newFixedThreadPool(2)) {
            // The same submission sent twice at once: both get the one payment.
            var payment = new RecordPayment(CASH, "100", TODAY, "B-2", null);
            var one = pool.submit(attempt(again, () -> ledger.record(caller(operatorA), operatorARole, repeated, key, payment)));
            var two = pool.submit(attempt(again, () -> ledger.record(caller(operatorA), operatorARole, repeated, key, payment)));
            again.countDown();
            assertThat(List.of(one.get(30, TimeUnit.SECONDS), two.get(30, TimeUnit.SECONDS))).containsExactly(true, true);
        }
        var race = new CountDownLatch(1);
        try (var pool = Executors.newFixedThreadPool(2)) {
            // A payment and an exemption at once: exactly one of them decides the obligation.
            var one = pool.submit(attempt(race, () -> ledger.record(caller(operatorA), operatorARole, raced, UUID.randomUUID(), new RecordPayment(CASH, "100", TODAY, "B-3", null))));
            var two = pool.submit(attempt(race, () -> ledger.exempt(caller(adminA), adminARole, raced, new Decide(0L, "Počasni član"))));
            race.countDown();
            assertThat(List.of(one.get(30, TimeUnit.SECONDS), two.get(30, TimeUnit.SECONDS))).containsExactlyInAnyOrder(true, false);
        }
        assertThat(count(owner, "SELECT count(*) FROM billing.payment WHERE obligation_id = '" + twice + "'")).isEqualTo(1);
        assertThat(count(owner, "SELECT count(*) FROM billing.payment WHERE obligation_id = '" + repeated + "'")).isEqualTo(1);
        assertThat(count(owner, "SELECT count(*) FROM billing.payment WHERE obligation_id = '" + raced + "'")
                + count(owner, "SELECT count(*) FROM billing.obligation WHERE id = '" + raced + "' AND outcome = 'EXEMPTED'")).isEqualTo(1);
    }

    @Test
    void rowPoliciesIsolateFeesAndProtectPayments() throws Exception {
        UUID regular = category(adminA, adminARole, "Redovni", "100", false);
        UUID honorary = category(adminA, adminARole, "Počasni", "40", true);
        UUID paid = approve(operatorA, operatorARole, person(operatorA, operatorARole, "Marko", "Šarić"), regular);
        UUID payment = ledger.record(caller(operatorA), operatorARole, paid, UUID.randomUUID(), new RecordPayment(CASH, "100", TODAY, "B-1", null))
                .details().payments().get(0).id();
        UUID unpaid = approve(operatorA, operatorARole, person(operatorA, operatorARole, "Ivo", "Kovač"), regular);
        UUID honoraryFee = approve(operatorA, operatorARole, person(operatorA, operatorARole, "Ana", "Marić"), honorary);
        UUID foreign = approve(operatorB, operatorBRole, person(operatorB, operatorBRole, "Petar", "Ilić"), category(adminB, adminBRole, "Redovni", "100", false));
        UUID foreignPayment = ledger.record(caller(operatorB), operatorBRole, foreign, UUID.randomUUID(), new RecordPayment(CASH, "100", TODAY, "B-1", null))
                .details().payments().get(0).id();

        try (var connection = runtime.getConnection()) {
            connection.setAutoCommit(false);
            // No identity, a warden, the administrative context and the system level see nothing.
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

            operational(connection, operatorA, operatorARole);
            assertThat(count(connection, "SELECT count(*) FROM billing.obligation")).isEqualTo(3);
            assertThat(count(connection, "SELECT count(*) FROM billing.payment")).isEqualTo(1);
            assertThat(count(connection, "SELECT count(*) FROM billing.obligation WHERE id = '" + foreign + "'")).isZero();
            connection.rollback();

            String insert = "INSERT INTO billing.payment(id,organization_id,obligation_id,method,amount,collected_on,reference,operation_key,recorded_by_id,recorded_at)"
                    + " VALUES ('" + UUID.randomUUID() + "','" + a + "','%s','CASH',%s,'%s','B-9','" + UUID.randomUUID() + "','%s',CURRENT_TIMESTAMP)";
            String decide = "UPDATE billing.obligation SET outcome = '%s', decided_at = CURRENT_TIMESTAMP, decided_by_id = '%s', decision_reason = 'Odluka' WHERE id = '%s'";
            String reverse = "UPDATE billing.payment SET reversed_at = CURRENT_TIMESTAMP, reversed_by_id = '%s', reversal_reason = 'Greška' WHERE id = '" + payment + "'";
            // An operator records a payment only in their own name, decides nothing, reverses, rewrites and deletes nothing.
            for (String forbidden : List.of(
                    insert.formatted(unpaid, "100", TODAY, adminARole),
                    decide.formatted("CLOSED", operatorARole, unpaid),
                    decide.formatted("EXEMPTED", operatorARole, honoraryFee),
                    "INSERT INTO billing.obligation(id,organization_id,kind,person_id,membership_id,amount,created_at,due_date,outcome,decided_at,decided_by_id,decision_reason)"
                            + " SELECT '" + UUID.randomUUID() + "',organization_id,kind,person_id,membership_id,amount,created_at,due_date,'EXEMPTED',CURRENT_TIMESTAMP,'"
                            + operatorARole + "','Odluka' FROM billing.obligation WHERE id = '" + unpaid + "'",
                    "UPDATE billing.obligation SET amount = 1", "UPDATE billing.obligation SET due_date = '2030-01-01'",
                    "UPDATE billing.payment SET amount = 1", "UPDATE billing.payment SET reference = 'B-2'", "UPDATE billing.payment SET collected_on = '2020-01-01'",
                    "DELETE FROM billing.payment", "DELETE FROM billing.obligation")) {
                operational(connection, operatorA, operatorARole);
                try (var q = connection.createStatement()) { assertSqlState("42501", () -> q.executeUpdate(forbidden)); }
                connection.rollback();
            }
            operational(connection, operatorA, operatorARole);
            try (var q = connection.createStatement()) {
                // A reversal is not there for an operator to write; a payment in their own name is.
                assertThat(q.executeUpdate(reverse.formatted(operatorARole))).isZero();
                assertThat(q.executeUpdate(insert.formatted(unpaid, "100", TODAY, operatorARole))).isEqualTo(1);
            }
            connection.rollback();
            for (String invalid : List.of(insert.formatted(unpaid, "90", TODAY, operatorARole), insert.formatted(unpaid, "100", TODAY.plusDays(1), operatorARole),
                    insert.formatted(foreign, "100", TODAY, operatorARole))) {
                operational(connection, operatorA, operatorARole);
                try (var q = connection.createStatement()) { assertSqlState("23514", () -> q.executeUpdate(invalid)); }
                connection.rollback();
            }
            operational(connection, operatorA, operatorARole);
            try (var q = connection.createStatement()) {
                // A second payment of a paid obligation is refused by the database as well.
                assertSqlState("23505", () -> q.executeUpdate(insert.formatted(paid, "100", TODAY, operatorARole)));
            }
            connection.rollback();

            // The administrator decides once, in their own name, while nothing settles the obligation.
            operational(connection, adminA, adminARole);
            try (var q = connection.createStatement()) {
                assertThat(q.executeUpdate(decide.formatted("EXEMPTED", adminARole, honoraryFee))).isEqualTo(1);
                assertSqlState("42501", () -> q.executeUpdate(decide.formatted("CLOSED", adminARole, honoraryFee)));
            }
            connection.rollback();
            for (String forbidden : List.of(decide.formatted("EXEMPTED", adminARole, unpaid), decide.formatted("CLOSED", adminARole, paid),
                    decide.formatted("CLOSED", operatorARole, unpaid), reverse.formatted(operatorARole),
                    "UPDATE billing.obligation SET outcome = NULL, decided_at = NULL, decided_by_id = NULL, decision_reason = NULL WHERE id = '" + unpaid + "'")) {
                operational(connection, adminA, adminARole);
                try (var q = connection.createStatement()) { assertSqlState("42501", () -> q.executeUpdate(forbidden)); }
                connection.rollback();
            }
            operational(connection, adminA, adminARole);
            try (var q = connection.createStatement()) {
                assertThat(q.executeUpdate(decide.formatted("CLOSED", adminARole, unpaid))).isEqualTo(1);
                assertThat(q.executeUpdate(reverse.formatted(adminARole))).isEqualTo(1);
                assertSqlState("42501", () -> q.executeUpdate(reverse.formatted(adminARole)));
            }
            connection.rollback();
            operational(connection, adminA, adminARole);
            try (var q = connection.createStatement()) {
                assertThat(q.executeUpdate("UPDATE billing.payment SET reversed_at = CURRENT_TIMESTAMP, reversed_by_id = '" + adminARole
                        + "', reversal_reason = 'Tuđa' WHERE id = '" + foreignPayment + "'")).isZero();
                assertThat(q.executeUpdate(decide.formatted("CLOSED", adminARole, foreign))).isZero();
            }
            connection.rollback();
        }
        assertThat(count(owner, "SELECT count(*) FROM billing.payment WHERE id = '" + payment + "' AND reversed_at IS NULL AND version = 0")).isEqualTo(1);
        assertThat(count(owner, "SELECT count(*) FROM billing.obligation WHERE organization_id = '" + a + "' AND outcome IS NULL")).isEqualTo(3);
    }

    @Test
    void databaseRejectsInvalidFeeRows() throws Exception {
        UUID category = category(adminA, adminARole, "Redovni", "100", false);
        UUID person = person(operatorA, operatorARole, "Marko", "Šarić");
        UUID obligation = approve(operatorA, operatorARole, person, category);
        UUID other = approve(operatorA, operatorARole, person(operatorA, operatorARole, "Ana", "Marić"), category);
        UUID third = approve(operatorA, operatorARole, person(operatorA, operatorARole, "Ivo", "Kovač"), category);
        UUID membership = membershipOf(obligation);
        UUID request = registry.request(caller(operatorA), operatorARole, new Request(person, category, SEASON.plusYears(2), SEASON.plusYears(3), null)).membership().id();

        String open = "INSERT INTO billing.obligation(id,organization_id,kind,person_id,membership_id,amount,created_at,due_date)"
                + " SELECT ?,?,'MEMBERSHIP_FEE',m.person_id,m.id,?,CURRENT_TIMESTAMP,?::date FROM membership.membership m WHERE m.id = ?";
        // An obligation belongs to an approved membership of its association and keeps the amount of its price.
        assertSqlState("23514", () -> execute(open, UUID.randomUUID(), a, 100, SEASON.toString(), request));
        assertSqlState("23514", () -> execute(open, UUID.randomUUID(), b, 100, SEASON.toString(), membership));
        assertSqlState("23505", () -> execute(open, UUID.randomUUID(), a, 100, SEASON.toString(), membership));
        // The migration account may open an obligation for an approved membership, as the migration does for earlier approvals.
        UUID thirdMembership = membershipOf(third);
        execute("DELETE FROM billing.obligation WHERE id = ?", third);
        assertSqlState("23514", () -> execute(open, UUID.randomUUID(), a, 90, SEASON.toString(), thirdMembership));
        UUID reopened = UUID.randomUUID();
        execute(open, reopened, a, 100, SEASON.toString(), thirdMembership);
        assertSqlState("23514", () -> execute("UPDATE billing.obligation SET outcome = 'CLOSED' WHERE id = ?", other));

        // A full payment of an undecided obligation, by staff of the association, collected by today.
        assertSqlState("23514", () -> execute(INSERT_PAYMENT, UUID.randomUUID(), a, obligation, "CASH", 90, TODAY.toString(), "B-1", UUID.randomUUID(), operatorARole));
        assertSqlState("23514", () -> execute(INSERT_PAYMENT, UUID.randomUUID(), a, obligation, "CASH", 100, TODAY.plusDays(1).toString(), "B-1", UUID.randomUUID(), operatorARole));
        assertSqlState("23514", () -> execute(INSERT_PAYMENT, UUID.randomUUID(), a, obligation, "CASH", 100, TODAY.toString(), "B-1", UUID.randomUUID(), wardenARole));
        assertSqlState("23514", () -> execute(INSERT_PAYMENT, UUID.randomUUID(), a, obligation, "CASH", 100, TODAY.toString(), "B-1", UUID.randomUUID(), operatorBRole));
        assertSqlState("23514", () -> execute(INSERT_PAYMENT, UUID.randomUUID(), b, obligation, "CASH", 100, TODAY.toString(), "B-1", UUID.randomUUID(), adminBRole));
        assertSqlState("23514", () -> execute(INSERT_PAYMENT, UUID.randomUUID(), a, obligation, "CARD", 100, TODAY.toString(), "B-1", UUID.randomUUID(), operatorARole));
        assertSqlState("23514", () -> execute(INSERT_PAYMENT, UUID.randomUUID(), a, obligation, "CASH", 100, TODAY.toString(), " ", UUID.randomUUID(), operatorARole));
        UUID key = UUID.randomUUID();
        UUID first = UUID.randomUUID();
        execute(INSERT_PAYMENT, first, a, obligation, "CASH", 100, TODAY.toString(), "B-1", key, operatorARole);
        assertSqlState("23505", () -> execute(INSERT_PAYMENT, UUID.randomUUID(), a, obligation, "BANK_TRANSFER", 100, TODAY.toString(), "TX-1", UUID.randomUUID(), operatorARole));
        // Receipt numbers are unique within the association and the year, bank references within the association, keys within the association.
        assertSqlState("23505", () -> execute(INSERT_PAYMENT, UUID.randomUUID(), a, other, "CASH", 100, TODAY.toString(), "b-1", UUID.randomUUID(), operatorARole));
        assertSqlState("23505", () -> execute(INSERT_PAYMENT, UUID.randomUUID(), a, other, "BANK_TRANSFER", 100, TODAY.toString(), "TX-1", key, operatorARole));
        execute(INSERT_PAYMENT, UUID.randomUUID(), a, other, "CASH", 100, TODAY.minusYears(1).toString(), "B-1", UUID.randomUUID(), operatorARole);
        execute("UPDATE billing.payment SET reversed_at = CURRENT_TIMESTAMP, reversed_by_id = ?, reversal_reason = 'Greška' WHERE obligation_id = ?", adminARole, other);
        execute(INSERT_PAYMENT, UUID.randomUUID(), a, other, "BANK_TRANSFER", 100, TODAY.toString(), "TX-1", UUID.randomUUID(), operatorARole);
        assertSqlState("23505", () -> execute(INSERT_PAYMENT, UUID.randomUUID(), a, reopened, "BANK_TRANSFER", 100, TODAY.toString(), "tx-1", UUID.randomUUID(), adminARole));
        // A reversal and a decision are complete or absent; a decided obligation takes no payment.
        assertSqlState("23514", () -> execute("UPDATE billing.payment SET reversed_at = CURRENT_TIMESTAMP WHERE id = ?", first));
        execute("UPDATE billing.payment SET reversed_at = CURRENT_TIMESTAMP, reversed_by_id = ?, reversal_reason = 'Greška' WHERE id = ?", adminARole, first);
        execute("UPDATE billing.obligation SET outcome = 'CLOSED', decided_at = CURRENT_TIMESTAMP, decided_by_id = ?, decision_reason = 'Istupanje' WHERE id = ?", adminARole, obligation);
        assertSqlState("23514", () -> execute(INSERT_PAYMENT, UUID.randomUUID(), a, obligation, "CASH", 100, TODAY.toString(), "B-7", UUID.randomUUID(), operatorARole));
        assertSqlState("23503", () -> execute("DELETE FROM billing.obligation WHERE id = ?", obligation));
        assertSqlState("23503", () -> execute("DELETE FROM membership.membership WHERE id = ?", membership));
    }

    private Callable<Boolean> attempt(CountDownLatch start, Callable<?> action) {
        return () -> {
            start.await();
            try { action.call(); return true; }
            catch (IllegalStateException | org.springframework.dao.DataIntegrityViolationException refused) { return false; }
        };
    }
    private UUID approve(UUID staff, UUID assignment, UUID person, UUID category) {
        var requested = registry.request(caller(staff), assignment, new Request(person, category, SEASON, SEASON.plusYears(1), null)).membership();
        registry.changeStatus(caller(staff), assignment, requested.id(), new ChangeStatus(requested.version(), APPROVED, null));
        return ledger.list(caller(staff), assignment, "", null, requested.id(), 0).items().get(0).id();
    }
    private UUID membershipOf(UUID obligation) throws SQLException {
        try (var q = owner.prepareStatement("SELECT membership_id FROM billing.obligation WHERE id = ?")) {
            q.setObject(1, obligation);
            try (var rows = q.executeQuery()) { rows.next(); return rows.getObject(1, UUID.class); }
        }
    }
    private UUID category(UUID admin, UUID assignment, String name, String amount, boolean exemption) {
        UUID id = catalog.create(caller(admin), assignment, new CreateCategory(name, exemption)).id();
        catalog.setFee(caller(admin), assignment, id, new SetFee(SEASON, amount));
        return id;
    }
    private UUID person(UUID staff, UUID assignment, String firstName, String lastName) {
        return people.register(caller(staff), assignment, new PersonRegistry.Register(firstName, lastName, LocalDate.of(1990, 5, 17), "BA", null, null, false)).person().id();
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
