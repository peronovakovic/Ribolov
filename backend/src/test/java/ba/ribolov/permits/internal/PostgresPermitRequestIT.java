package ba.ribolov.permits.internal;

import ba.ribolov.access.api.OperationalAccess;
import ba.ribolov.access.api.PortalAccounts;
import ba.ribolov.billing.api.PermitCharges.RecordPayment;
import ba.ribolov.billing.internal.application.FeeLedger;
import ba.ribolov.billing.model.Obligation.State;
import ba.ribolov.membership.internal.application.MembershipCatalog;
import ba.ribolov.membership.internal.application.MembershipCatalog.CreateCategory;
import ba.ribolov.membership.internal.application.MembershipCatalog.SetFee;
import ba.ribolov.membership.internal.application.MembershipRegistry;
import ba.ribolov.membership.internal.application.MembershipRegistry.ChangeStatus;
import ba.ribolov.membership.internal.application.MembershipRegistry.Request;
import ba.ribolov.people.internal.application.PersonRegistry;
import ba.ribolov.people.model.VerificationMethod;
import ba.ribolov.permits.api.PermitChecks.Verdict;
import ba.ribolov.permits.internal.application.AnglerPermits;
import ba.ribolov.permits.internal.application.IssuedPermits;
import ba.ribolov.permits.internal.application.PermitCatalog;
import ba.ribolov.permits.internal.application.PermitCatalog.Confirm;
import ba.ribolov.permits.internal.application.PermitCatalog.Draft;
import ba.ribolov.permits.internal.application.PermitRefunds;
import ba.ribolov.permits.internal.application.PermitRequests;
import ba.ribolov.permits.internal.application.PermitRequests.Close;
import ba.ribolov.permits.internal.application.PermitRequests.Submit;
import ba.ribolov.permits.model.Permit;
import ba.ribolov.permits.internal.domain.PermitRequest.Status;
import ba.ribolov.permits.internal.domain.ProductVersion.Duration;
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
import static ba.ribolov.membership.model.MembershipStatus.APPROVED;
import static ba.ribolov.permits.internal.domain.ProductVersion.Duration.*;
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
class PostgresPermitRequestIT {
    private static final String ISSUER = "https://identity.example.test";
    private static final ZoneId ZONE = ZoneId.of("Europe/Sarajevo");
    private static final LocalDate TODAY = LocalDate.now(ZONE);
    private static final String INSERT_PERMIT = "INSERT INTO permits.permit(id,number,request_id,organization_id,person_id,product_id,product_version_id,"
            + "holder_first_name,holder_last_name,starts_at,ends_at,amount,issued_by_id,issued_at)"
            + " SELECT ?,?,r.id,r.organization_id,r.person_id,v.product_id,v.id,?,s.last_name,"
            + " CASE r.start_mode WHEN 'ON_DATE' THEN r.first_day::timestamp AT TIME ZONE 'Europe/Sarajevo' ELSE CURRENT_TIMESTAMP END,"
            + " r.ends_at,r.amount,?,CURRENT_TIMESTAMP FROM permits.permit_request r JOIN permits.product_version v ON v.id = r.product_version_id"
            + " JOIN people.person s ON s.id = r.person_id WHERE r.id = ?";
    @Autowired PermitCatalog catalog;
    @Autowired PermitRequests requests;
    @Autowired IssuedPermits permits;
    @Autowired AnglerPermits portal;
    @Autowired PermitRefunds refunds;
    @Autowired PersonRegistry people;
    @Autowired MembershipCatalog categories;
    @Autowired MembershipRegistry memberships;
    @Autowired FeeLedger ledger;
    @Autowired FishingBanRegister bans;
    @Autowired DataSource runtime;
    private Connection owner;
    private final List<UUID> users = new ArrayList<>(), organizations = new ArrayList<>(), areas = new ArrayList<>();
    private UUID adminA, operatorA, wardenA, adminB, operatorB, sys, a, b;
    private UUID adminARole, operatorARole, wardenARole, adminBRole, operatorBRole, sysRole;

    @BeforeEach
    void fixtures() throws Exception {
        owner = DriverManager.getConnection(System.getenv("IT_DATABASE_URL"), System.getenv("IT_MIGRATION_USERNAME"), System.getenv("IT_MIGRATION_PASSWORD"));
        adminA = user("Admin A"); operatorA = user("Operater A"); wardenA = user("Čuvar A"); adminB = user("Admin B");
        operatorB = user("Operater B"); sys = user("System");
        a = organization("A", "ASSOCIATION"); b = organization("B", "ASSOCIATION");
        adminARole = role(adminA, a, "ASSOCIATION_ADMIN");
        operatorARole = role(operatorA, a, "OPERATOR");
        wardenARole = role(wardenA, a, "WARDEN");
        adminBRole = role(adminB, b, "ASSOCIATION_ADMIN");
        operatorBRole = role(operatorB, b, "OPERATOR");
        sysRole = role(sys, null, "SYSTEM_ADMIN");
    }
    @AfterEach
    void cleanup() throws Exception {
        if (owner == null) return;
        try {
            for (UUID organization : organizations) {
                // Replacements first, since each one names the permit it replaced.
                execute("DELETE FROM permits.permit WHERE organization_id = ? AND replaces_id IS NOT NULL", organization);
                execute("DELETE FROM permits.permit WHERE organization_id = ?", organization);
                execute("DELETE FROM permits.permit_request WHERE organization_id = ?", organization);
                execute("DELETE FROM billing.refund WHERE organization_id = ?", organization);
                execute("DELETE FROM billing.payment WHERE organization_id = ?", organization);
                execute("DELETE FROM billing.obligation WHERE organization_id = ?", organization);
                execute("DELETE FROM membership.membership_event WHERE organization_id = ?", organization);
                execute("DELETE FROM membership.membership WHERE organization_id = ?", organization);
                execute("DELETE FROM membership.association_member WHERE registration_id IN (SELECT id FROM people.person_registration WHERE organization_id = ?)", organization);
                execute("DELETE FROM membership.membership_fee WHERE category_id IN (SELECT id FROM membership.membership_category WHERE organization_id = ?)", organization);
                execute("DELETE FROM membership.membership_category WHERE organization_id = ?", organization);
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
                    execute("DELETE FROM people.person_account WHERE person_id = ?", person);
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
    void staffKeepRequestsWithRuntimeAccountAndAssociationsAreIsolated() throws Exception {
        UUID vrbas = area("Vrbas", a);
        UUID sana = area("Sana", b);
        UUID weekly = product(adminA, adminARole, "Sedmodnevna", "15", null, DATE_RANGE, 7, false, vrbas);
        UUID free = product(adminA, adminARole, "Dječija", "0", "Odluka skupštine", DAY, null, false, vrbas);
        UUID members = product(adminA, adminARole, "Za članove", "10", null, DAY, null, true, vrbas);
        UUID foreign = product(adminB, adminBRole, "Dnevna", "10", null, DAY, null, false, sana);
        UUID marko = verified(operatorA, operatorARole, "Marko", "Šarić");

        var entered = requests.create(caller(operatorA), operatorARole, new Submit(marko, weekly, TODAY.plusDays(2), TODAY.plusDays(4)));
        UUID id = entered.request().id();
        var approved = requests.approve(caller(operatorA), operatorARole, id, new PermitRequests.Confirm(entered.request().version()));
        assertThat(approved.request().payment()).isEqualTo(State.UNSETTLED);
        assertThat(count(owner, "SELECT count(*) FROM billing.obligation o JOIN permits.permit_request r ON r.obligation_id = o.id"
                + " WHERE r.id = '" + id + "' AND o.kind = 'PERMIT' AND o.membership_id IS NULL AND o.amount = 15 AND o.person_id = '" + marko + "'")).isEqualTo(1);
        var paid = requests.pay(caller(operatorA), operatorARole, id, UUID.randomUUID(), new RecordPayment(CASH, "15", TODAY, "D-1", null));
        assertThat(paid.details().request().payment()).isEqualTo(State.SETTLED);
        var issued = requests.issue(caller(operatorA), operatorARole, id);
        assertThat(issued.request().status()).isEqualTo(Status.ISSUED);
        assertThat(issued.permit().holder()).isEqualTo("Marko Šarić");
        assertThat(requests.issue(caller(adminA), adminARole, id).permit().number()).isEqualTo(issued.permit().number());
        assertThat(count(owner, "SELECT count(*) FROM permits.permit WHERE request_id = '" + id + "' AND number = '" + issued.permit().number()
                + "' AND starts_at = '" + TODAY.plusDays(2) + "'::timestamp AT TIME ZONE 'Europe/Sarajevo'")).isEqualTo(1);

        // A free permit is issued at approval; an unpaid approved request is cancelled together with its obligation.
        var freeEntered = requests.create(caller(operatorA), operatorARole, new Submit(marko, free, TODAY, null));
        assertThat(requests.approve(caller(operatorA), operatorARole, freeEntered.request().id(), new PermitRequests.Confirm(freeEntered.request().version()))
                .request().status()).isEqualTo(Status.ISSUED);
        var later = requests.create(caller(adminA), adminARole, new Submit(marko, weekly, TODAY.plusDays(6), TODAY.plusDays(6)));
        var laterApproved = requests.approve(caller(adminA), adminARole, later.request().id(), new PermitRequests.Confirm(later.request().version()));
        var cancelled = requests.cancel(caller(operatorA), operatorARole, later.request().id(), new Close(laterApproved.request().version(), "Odustao"));
        assertThat(cancelled.request().payment()).isEqualTo(State.CLOSED);

        // Membership with the fee paid, checked with the runtime account; a ban blocks the sale.
        UUID ana = verified(operatorA, operatorARole, "Ana", "Marić");
        assertThatThrownBy(() -> requests.create(caller(operatorA), operatorARole, new Submit(ana, members, TODAY.plusDays(1), null)))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("aktivno članstvo");
        UUID category = categories.create(caller(adminA), adminARole, new CreateCategory("Redovni", false)).id();
        categories.setFee(caller(adminA), adminARole, category, new SetFee(TODAY.minusDays(10), "50"));
        var membership = memberships.request(caller(operatorA), operatorARole, new Request(ana, category, TODAY.minusDays(10), TODAY.plusDays(355), null)).membership();
        memberships.changeStatus(caller(operatorA), operatorARole, membership.id(), new ChangeStatus(membership.version(), APPROVED, null));
        UUID fee = ledger.list(caller(operatorA), operatorARole, "", null, membership.id(), 0).items().get(0).id();
        ledger.record(caller(operatorA), operatorARole, fee, UUID.randomUUID(), new FeeLedger.RecordPayment(CASH, "50", TODAY, "C-1", null));
        var member = requests.create(caller(operatorA), operatorARole, new Submit(ana, members, TODAY.plusDays(1), null));
        bans.publish(caller(adminA), adminARole, new FishingBanRegister.Publish(vrbas, TODAY.plusDays(1), TODAY.plusDays(1), "Mrijest"));
        assertThatThrownBy(() -> requests.approve(caller(operatorA), operatorARole, member.request().id(), new PermitRequests.Confirm(member.request().version())))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("Mrijest");

        // B sees nothing of A, and A cannot ask for a permit of B or for a person it does not keep.
        assertThat(requests.list(caller(operatorA), operatorARole, "", null, 0).items()).hasSize(4);
        assertThat(requests.list(caller(adminB), adminBRole, "", null, 0).items()).isEmpty();
        assertThatThrownBy(() -> requests.get(caller(operatorB), operatorBRole, id)).isInstanceOf(EntityNotFoundException.class);
        assertThatThrownBy(() -> requests.issue(caller(adminB), adminBRole, id)).isInstanceOf(EntityNotFoundException.class);
        assertThatThrownBy(() -> requests.create(caller(operatorA), operatorARole, new Submit(marko, foreign, TODAY.plusDays(1), null)))
                .isInstanceOf(EntityNotFoundException.class);
        assertThatThrownBy(() -> requests.create(caller(operatorB), operatorBRole, new Submit(marko, foreign, TODAY.plusDays(1), null)))
                .isInstanceOf(EntityNotFoundException.class);
        assertThatThrownBy(() -> requests.list(caller(wardenA), wardenARole, "", null, 0)).isInstanceOf(AccessDeniedException.class);
        assertThatThrownBy(() -> requests.list(caller(sys), sysRole, "", null, 0)).isInstanceOf(AccessDeniedException.class);
        // The fee screens of A keep showing only the membership fee.
        assertThat(ledger.list(caller(adminA), adminARole, "", null, null, 0).items()).extracting(FeeLedger.View::id).containsExactly(fee);
    }

    @Test
    void concurrentIssuingGivesOnePermitAndEveryPermitItsOwnNumber() throws Exception {
        UUID vrbas = area("Vrbas", a);
        UUID daily = product(adminA, adminARole, "Dnevna", "20", null, DAY, null, false, vrbas);
        UUID first = paidRequest(verified(operatorA, operatorARole, "Marko", "Šarić"), daily, TODAY.plusDays(1), "D-0");
        requests.issue(caller(operatorA), operatorARole, first);
        var names = List.of("Ana", "Ivo", "Eva", "Una", "Edo", "Ema");
        for (int round = 0; round < 3; round++) {
            UUID one = paidRequest(verified(operatorA, operatorARole, names.get(2 * round), "Marić"), daily, TODAY.plusDays(1), "D-" + round + "-1");
            UUID other = paidRequest(verified(operatorA, operatorARole, names.get(2 * round + 1), "Kovač"), daily, TODAY.plusDays(1), "D-" + round + "-2");
            var start = new CountDownLatch(1);
            var pool = Executors.newFixedThreadPool(3);
            try {
                var twice = pool.submit(issue(start, one, operatorA, operatorARole));
                var again = pool.submit(issue(start, one, adminA, adminARole));
                var separate = pool.submit(issue(start, other, operatorA, operatorARole));
                start.countDown();
                String number = twice.get(30, TimeUnit.SECONDS);
                // Issuing one request twice returns the same permit; another request gets another number.
                assertThat(again.get(30, TimeUnit.SECONDS)).isEqualTo(number);
                assertThat(separate.get(30, TimeUnit.SECONDS)).isNotEqualTo(number);
            } finally {
                pool.shutdownNow();
            }
            assertThat(count(owner, "SELECT count(*) FROM permits.permit WHERE request_id IN ('" + one + "','" + other + "')")).isEqualTo(2);
        }
        assertThat(count(owner, "SELECT count(DISTINCT number) FROM permits.permit WHERE organization_id = '" + a + "'")).isEqualTo(7);
        assertThat(count(owner, "SELECT count(*) FROM permits.permit_number WHERE calendar_year = " + TODAY.getYear()
                + " AND last_number >= 7")).isEqualTo(1);
    }

    @Test
    void rowPoliciesIsolateRequestsAndAllowOnlyTheirSteps() throws Exception {
        UUID vrbas = area("Vrbas", a);
        UUID sana = area("Sana", b);
        UUID weekly = product(adminA, adminARole, "Sedmodnevna", "15", null, DATE_RANGE, 7, false, vrbas);
        UUID foreignProduct = product(adminB, adminBRole, "Dnevna", "10", null, DAY, null, false, sana);
        UUID marko = verified(operatorA, operatorARole, "Marko", "Šarić");
        UUID submitted = requests.create(caller(operatorA), operatorARole, new Submit(marko, weekly, TODAY.plusDays(2), TODAY.plusDays(3))).request().id();
        UUID paid = paidRequest(marko, weekly, TODAY.plusDays(5), "D-1");
        UUID petar = verified(operatorB, operatorBRole, "Petar", "Ilić");
        UUID foreign = requests.create(caller(operatorB), operatorBRole, new Submit(petar, foreignProduct, TODAY.plusDays(1), null)).request().id();
        String close = "UPDATE permits.permit_request SET status = '%s', closed_by_id = '%s', closed_at = CURRENT_TIMESTAMP, close_reason = 'Odustao' WHERE id = '%s'";

        try (var connection = runtime.getConnection()) {
            connection.setAutoCommit(false);
            // No identity, a warden, the administrative context and the system level see no requests or permits.
            operational(connection, wardenA, wardenARole);
            assertThat(count(connection, "SELECT count(*) FROM permits.permit_request")).isZero();
            connection.rollback();
            assertThat(count(connection, "SELECT count(*) FROM permits.permit_request")).isZero();
            connection.rollback();
            administrative(connection, adminA, adminARole);
            assertThat(count(connection, "SELECT count(*) FROM permits.permit_request")).isZero();
            connection.rollback();
            administrative(connection, sys, sysRole);
            assertThat(count(connection, "SELECT count(*) FROM permits.permit_request")).isZero();
            connection.rollback();

            // An operator of A reads the requests of A only.
            operational(connection, operatorA, operatorARole);
            assertThat(count(connection, "SELECT count(*) FROM permits.permit_request")).isEqualTo(2);
            assertThat(count(connection, "SELECT count(*) FROM permits.permit_request WHERE id = '" + foreign + "'")).isZero();
            connection.rollback();

            // The content never changes and nothing is deleted; a step is taken in one's own name only.
            for (String forbidden : List.of("UPDATE permits.permit_request SET amount = 1 WHERE id = '" + submitted + "'",
                    "UPDATE permits.permit_request SET first_day = first_day + 1 WHERE id = '" + submitted + "'",
                    "DELETE FROM permits.permit_request WHERE id = '" + submitted + "'",
                    "UPDATE permits.permit_request SET status = 'ISSUED' WHERE id = '" + submitted + "'",
                    close.formatted("REJECTED", adminARole, submitted),
                    close.formatted("CANCELLED", operatorARole, paid),
                    "DELETE FROM permits.permit_number")) {
                operational(connection, operatorA, operatorARole);
                try (var q = connection.createStatement()) {
                    assertThatThrownBy(() -> q.executeUpdate(forbidden)).as(forbidden).isInstanceOf(SQLException.class)
                            .satisfies(e -> assertThat(((SQLException) e).getSQLState()).isIn("42501", "23514"));
                }
                connection.rollback();
            }
            // Not even the administrator reverses the payment of a permit request: its money is returned by a refund.
            operational(connection, adminA, adminARole);
            try (var q = connection.createStatement()) {
                assertSqlState("42501", () -> q.executeUpdate("UPDATE billing.payment SET reversed_at = CURRENT_TIMESTAMP, reversed_by_id = '" + adminARole
                        + "', reversal_reason = 'Greška' WHERE obligation_id = (SELECT obligation_id FROM permits.permit_request WHERE id = '" + paid + "')"));
            }
            connection.rollback();
            // A permit is not written for an unpaid request, nor in the name of another.
            operational(connection, operatorA, operatorARole);
            try (var q = connection.prepareStatement(INSERT_PERMIT)) {
                q.setObject(1, UUID.randomUUID()); q.setString(2, "2099-000001"); q.setString(3, "Marko"); q.setObject(4, adminARole); q.setObject(5, paid);
                assertThatThrownBy(q::executeUpdate).isInstanceOf(SQLException.class)
                        .satisfies(e -> assertThat(((SQLException) e).getSQLState()).isIn("42501", "23514"));
            }
            connection.rollback();
            // The operator rejects a submitted request of A in their own name, and nothing of B.
            operational(connection, operatorA, operatorARole);
            try (var q = connection.createStatement()) {
                assertThat(q.executeUpdate(close.formatted("REJECTED", operatorARole, foreign))).isZero();
                assertThat(q.executeUpdate(close.formatted("REJECTED", operatorARole, submitted))).isEqualTo(1);
            }
            connection.rollback();
        }
        assertThat(count(owner, "SELECT count(*) FROM permits.permit_request WHERE id = '" + submitted + "' AND status = 'SUBMITTED' AND version = 0")).isEqualTo(1);
    }

    @Test
    void databaseRejectsInvalidRequestsAndPermits() throws Exception {
        UUID vrbas = area("Vrbas", a);
        UUID weekly = product(adminA, adminARole, "Sedmodnevna", "15", null, DATE_RANGE, 7, false, vrbas);
        UUID marko = verified(operatorA, operatorARole, "Marko", "Šarić");
        UUID stranger = verified(operatorB, operatorBRole, "Petar", "Ilić");
        UUID version = single("SELECT v.id FROM permits.product_version v WHERE v.product_id = '" + weekly + "'");
        String enter = "INSERT INTO permits.permit_request(id,organization_id,person_id,product_version_id,start_mode,first_day,ends_at,amount,status,"
                + "submitted_by_id,submitted_at) VALUES (?,?,?,?,'ON_DATE',?::date,(?::date)::timestamp AT TIME ZONE 'Europe/Sarajevo',?,'SUBMITTED',?,CURRENT_TIMESTAMP)";
        // Entered for a person the association keeps, under the price of the version, not for a past day, by its staff.
        assertSqlState("23514", () -> execute(enter, UUID.randomUUID(), a, stranger, version, TODAY.plusDays(1).toString(), TODAY.plusDays(2).toString(), 15, operatorARole));
        assertSqlState("23514", () -> execute(enter, UUID.randomUUID(), a, marko, version, TODAY.plusDays(1).toString(), TODAY.plusDays(2).toString(), 10, operatorARole));
        assertSqlState("23514", () -> execute(enter, UUID.randomUUID(), a, marko, version, TODAY.minusDays(1).toString(), TODAY.toString(), 15, operatorARole));
        assertSqlState("23514", () -> execute(enter, UUID.randomUUID(), a, marko, version, TODAY.plusDays(1).toString(), TODAY.plusDays(2).toString(), 15, wardenARole));
        assertSqlState("23514", () -> execute(enter, UUID.randomUUID(), b, marko, version, TODAY.plusDays(1).toString(), TODAY.plusDays(2).toString(), 15, adminBRole));
        assertSqlState("23514", () -> execute(enter, UUID.randomUUID(), a, marko, version, TODAY.plusDays(2).toString(), TODAY.plusDays(2).toString(), 15, operatorARole));

        // A paid request, and a second one for the same days that the application would not have let in.
        UUID issued = paidRequest(marko, weekly, TODAY.plusDays(2), "D-1");
        UUID twin = UUID.randomUUID();
        execute(enter, twin, a, marko, version, TODAY.plusDays(2).toString(), TODAY.plusDays(4).toString(), 15, operatorARole);
        assertSqlState("42501", () -> execute("UPDATE permits.permit_request SET status = 'ISSUED' WHERE id = ?", twin));
        assertSqlState("42501", () -> execute("UPDATE permits.permit_request SET amount = 1 WHERE id = ?", twin));
        UUID obligation = UUID.randomUUID();
        String open = "INSERT INTO billing.obligation(id,organization_id,kind,person_id,amount,created_at,due_date) VALUES (?,?,'PERMIT',?,?,CURRENT_TIMESTAMP,?::date)";
        assertSqlState("23514", () -> execute(open, UUID.randomUUID(), a, stranger, 15, TODAY.toString()));
        assertSqlState("23514", () -> execute(open, UUID.randomUUID(), a, marko, 0, TODAY.toString()));
        assertSqlState("23514", () -> execute("INSERT INTO billing.obligation(id,organization_id,kind,person_id,membership_id,amount,created_at,due_date)"
                + " VALUES (?,?,'PERMIT',?,?,15,CURRENT_TIMESTAMP,?::date)", UUID.randomUUID(), a, marko, UUID.randomUUID(), TODAY.toString()));
        execute(open, obligation, a, marko, 15, TODAY.toString());
        String approve = "UPDATE permits.permit_request SET status = 'APPROVED', approved_by_id = ?, approved_at = CURRENT_TIMESTAMP,"
                + " payment_due_at = ends_at, obligation_id = ? WHERE id = ?";
        assertSqlState("42501", () -> execute(approve, wardenARole, obligation, twin));
        // The obligation of another request stays with it.
        assertSqlState("23505", () -> execute(approve, operatorARole, single("SELECT obligation_id FROM permits.permit_request WHERE id = '" + issued + "'"), twin));
        execute(approve, operatorARole, obligation, twin);
        // An unpaid request gets no permit, and neither does a holder under another name.
        assertSqlState("23514", () -> insertPermit(twin, "2099-000001", "Marko", operatorARole));
        execute("INSERT INTO billing.payment(id,organization_id,obligation_id,method,amount,collected_on,reference,operation_key,recorded_by_id,recorded_at)"
                + " VALUES (?,?,?,'CASH',15,(CURRENT_TIMESTAMP AT TIME ZONE 'Europe/Sarajevo')::date,'D-2',?,?,CURRENT_TIMESTAMP)", UUID.randomUUID(), a, obligation, UUID.randomUUID(), operatorARole);
        assertSqlState("23514", () -> insertPermit(twin, "2099-000001", "Mirko", operatorARole));
        assertSqlState("23514", () -> insertPermit(twin, "2099-000001", "Marko", wardenARole));
        assertSqlState("23514", () -> insertPermit(twin, "broj 1", "Marko", operatorARole));
        // The first permit is issued; the second overlaps it for the same person and product.
        requests.issue(caller(operatorA), operatorARole, issued);
        assertSqlState("23P01", () -> insertPermit(twin, "2099-000001", "Marko", operatorARole));
        // A permit never changes, and the request, the obligation and the person behind it stay.
        UUID permit = single("SELECT id FROM permits.permit WHERE request_id = '" + issued + "'");
        assertSqlState("42501", () -> execute("UPDATE permits.permit SET ends_at = ends_at + interval '1 day' WHERE id = ?", permit));
        assertSqlState("23503", () -> execute("DELETE FROM permits.permit_request WHERE id = ?", issued));
        assertSqlState("23503", () -> execute("DELETE FROM billing.obligation WHERE id = ?", obligation));
        assertSqlState("42501", () -> execute("UPDATE permits.permit_number SET last_number = last_number + 2"));
    }

    @Test
    void administratorRevokesOnceWithRuntimeAccountAndTheCheckSeesBansAndRevocation() throws Exception {
        UUID vrbas = area("Vrbas", a);
        UUID daily = product(adminA, adminARole, "Dnevna", "20", null, DAY, null, false, vrbas);
        UUID marko = verified(operatorA, operatorARole, "Marko", "Šarić");
        UUID request = paidRequest(marko, daily, TODAY.plusDays(1), "D-1");
        var permit = requests.issue(caller(operatorA), operatorARole, request).permit();
        Instant noon = TODAY.plusDays(1).atStartOfDay(ZONE).toInstant().plusSeconds(12 * 3600);

        // The check reads the permit and the bans of the issuer through the row policies of the operator.
        assertThat(permits.check(caller(operatorA), operatorARole, permit.number(), vrbas, noon).verdict()).isEqualTo(Verdict.VALID);
        bans.publish(caller(adminA), adminARole, new FishingBanRegister.Publish(vrbas, TODAY.plusDays(1), TODAY.plusDays(1), "Mrijest"));
        var banned = permits.check(caller(operatorA), operatorARole, permit.number(), vrbas, noon);
        assertThat(banned.verdict()).isEqualTo(Verdict.FISHING_BANNED);
        assertThat(banned.bans()).singleElement().satisfies(ban -> assertThat(ban.reason()).isEqualTo("Mrijest"));
        assertThatThrownBy(() -> permits.check(caller(operatorB), operatorBRole, permit.number(), null, null)).isInstanceOf(EntityNotFoundException.class);
        assertThatThrownBy(() -> permits.check(caller(wardenA), wardenARole, permit.number(), vrbas, null)).isInstanceOf(AccessDeniedException.class);

        // Only the administrator of the issuer revokes; of two revocations at once, one takes effect.
        assertThatThrownBy(() -> permits.revoke(caller(operatorA), operatorARole, permit.id(), new IssuedPermits.Revoke("Greška")))
                .isInstanceOf(AccessDeniedException.class);
        assertThatThrownBy(() -> permits.revoke(caller(adminB), adminBRole, permit.id(), new IssuedPermits.Revoke("Greška")))
                .isInstanceOf(EntityNotFoundException.class);
        var start = new CountDownLatch(1);
        var pool = Executors.newFixedThreadPool(2);
        var outcomes = new ArrayList<String>();
        try {
            var revocations = new ArrayList<Future<String>>();
            for (String reason : List.of("Pogrešno ime", "Pogrešan proizvod"))
                revocations.add(pool.submit(() -> { start.await(); return permits.revoke(caller(adminA), adminARole, permit.id(), new IssuedPermits.Revoke(reason)).revocationReason(); }));
            start.countDown();
            for (var revocation : revocations) {
                try { outcomes.add(revocation.get(30, TimeUnit.SECONDS)); }
                catch (ExecutionException e) { assertThat(e.getCause()).isInstanceOf(IllegalStateException.class).hasMessageContaining("već opozvana"); }
            }
        } finally {
            pool.shutdownNow();
        }
        assertThat(outcomes).hasSize(1);
        assertThat(count(owner, "SELECT count(*) FROM permits.permit WHERE id = '" + permit.id() + "' AND revoked_by_id = '" + adminARole
                + "' AND revocation_reason = '" + outcomes.get(0) + "' AND revoked_at <= CURRENT_TIMESTAMP")).isEqualTo(1);
        var revoked = permits.check(caller(operatorA), operatorARole, permit.number(), vrbas, null);
        assertThat(revoked.verdict()).isEqualTo(Verdict.REVOKED);
        assertThat(revoked.revokedBy()).isEqualTo("Admin A");

        // A revoked permit no longer holds the period: once the ban is withdrawn, a new one of the same product is issued for the same day.
        bans.list(caller(adminA), adminARole).forEach(ban -> bans.lift(caller(adminA), adminARole, ban.id(), new FishingBanRegister.Lift(ban.version(), "Greška")));
        UUID again = paidRequest(marko, daily, TODAY.plusDays(1), "D-2");
        String number = requests.issue(caller(operatorA), operatorARole, again).permit().number();
        assertThat(count(owner, "SELECT count(*) FROM permits.permit WHERE person_id = '" + marko + "' AND revoked_at IS NULL AND number = '" + number + "'"))
                .isEqualTo(1);
        assertThat(permits.list(caller(operatorA), operatorARole, "", Permit.State.REVOKED, 0).items())
                .extracting(IssuedPermits.PermitView::number).containsExactly(permit.number());
    }

    @Test
    void wardenChecksWithRuntimeAccountAndReadsOnlyWhatACheckShows() throws Exception {
        UUID vrbas = area("Vrbas", a);
        UUID una = area("Una", a);
        UUID drina = area("Drina", b);
        UUID daily = product(adminA, adminARole, "Dnevna", "20", null, DAY, null, false, vrbas, una);
        catalog.create(caller(adminA), adminARole, new Draft(null, "Nacrt", STANDARD, false, "5", null, DAY, null, TODAY, null, null, List.of(vrbas)));
        product(adminB, adminBRole, "Dnevna B", "10", null, DAY, null, false, drina);
        UUID marko = verified(operatorA, operatorARole, "Marko", "Šarić");
        verified(operatorA, operatorARole, "Ana", "Kovač");
        verified(operatorB, operatorBRole, "Petar", "Ilić");
        var permit = requests.issue(caller(operatorA), operatorARole, paidRequest(marko, daily, TODAY, "D-1")).permit();
        bans.publish(caller(adminB), adminBRole, new FishingBanRegister.Publish(drina, TODAY.plusDays(1), TODAY.plusDays(1), "Mrijest B"));

        // Without an area in effect the warden checks and reads nothing.
        assertThatThrownBy(() -> permits.check(caller(wardenA), wardenARole, permit.number(), vrbas, null)).isInstanceOf(AccessDeniedException.class);
        try (var connection = runtime.getConnection()) {
            connection.setAutoCommit(false);
            operational(connection, wardenA, wardenARole);
            assertThat(count(connection, "SELECT count(*) FROM permits.permit")).isZero();
            assertThat(count(connection, "SELECT count(*) FROM people.person")).isZero();
            connection.rollback();
        }

        // In its own area the warden checks through its own row policies: holder, coverage, bans and revocation.
        execute("INSERT INTO access.territorial_authorization(id,assignment_id,area_id,valid_from) VALUES (?,?,?,CURRENT_TIMESTAMP - interval '1 minute')",
                UUID.randomUUID(), wardenARole, vrbas);
        var valid = permits.check(caller(wardenA), wardenARole, permit.number(), vrbas, null);
        assertThat(valid.verdict()).isEqualTo(Verdict.VALID);
        assertThat(valid.permit().holder()).isEqualTo("Marko Šarić");
        assertThat(valid.permit().person().birthDate()).isEqualTo(LocalDate.of(1990, 5, 17));
        assertThat(valid.permit().product().areas()).extracting(IssuedPermits.AreaView::name).containsExactly("Una", "Vrbas");
        assertThatThrownBy(() -> permits.check(caller(wardenA), wardenARole, permit.number(), una, null)).isInstanceOf(AccessDeniedException.class);
        bans.publish(caller(adminA), adminARole, new FishingBanRegister.Publish(vrbas, TODAY, TODAY, "Mrijest"));
        assertThat(permits.check(caller(wardenA), wardenARole, permit.number(), vrbas, null).verdict()).isEqualTo(Verdict.FISHING_BANNED);
        permits.revoke(caller(adminA), adminARole, permit.id(), new IssuedPermits.Revoke("Zapisnik 7/2026"));
        var revoked = permits.check(caller(wardenA), wardenARole, permit.number(), vrbas, null);
        assertThat(revoked.verdict()).isEqualTo(Verdict.REVOKED);
        assertThat(revoked.revocationReason()).isEqualTo("Zapisnik 7/2026");
        assertThat(revoked.revokedBy()).isNull();

        // The runtime account shows the warden the permits of A, their holders, published versions with their areas and
        // the bans of A; no other person, request, payment, staff account or record of B, and it writes nothing.
        try (var connection = runtime.getConnection()) {
            connection.setAutoCommit(false);
            operational(connection, wardenA, wardenARole);
            assertThat(count(connection, "SELECT count(*) FROM permits.permit")).isEqualTo(1);
            assertThat(count(connection, "SELECT count(*) FROM people.person")).isEqualTo(1);
            assertThat(count(connection, "SELECT count(*) FROM people.person WHERE id = '" + marko + "'")).isEqualTo(1);
            assertThat(count(connection, "SELECT count(*) FROM permits.product_version")).isEqualTo(1);
            assertThat(count(connection, "SELECT count(*) FROM permits.product_version_area")).isEqualTo(2);
            assertThat(count(connection, "SELECT count(*) FROM waters.fishing_area")).isEqualTo(2);
            assertThat(count(connection, "SELECT count(*) FROM rules.fishing_ban")).isEqualTo(1);
            assertThat(count(connection, "SELECT count(*) FROM access.application_user WHERE id <> '" + wardenA + "'")).isZero();
            for (String table : List.of("permits.permit_request", "permits.permit_product", "permits.permit_number", "billing.obligation",
                    "billing.payment", "billing.refund", "people.person_registration", "people.identity_verification", "people.person_event",
                    "membership.membership"))
                assertThat(count(connection, "SELECT count(*) FROM " + table)).as(table).isZero();
            try (var q = connection.createStatement()) {
                assertThat(q.executeUpdate("UPDATE permits.permit SET revocation_reason = 'Na vodi'")).isZero();
                assertThat(q.executeUpdate("UPDATE rules.fishing_ban SET lifted_at = CURRENT_TIMESTAMP, lifted_by_id = '" + wardenARole
                        + "', lift_reason = 'Na vodi'")).isZero();
            }
            refused(connection, "42501", "INSERT INTO waters.fishing_area(id,name) VALUES ('" + UUID.randomUUID() + "','Nova')");
            connection.rollback();
        }
    }

    @Test
    void anglerReadsOnlyTheirOwnPermitsWithRuntimeAccount() throws Exception {
        UUID vrbas = area("Vrbas", a);
        UUID una = area("Una", a);
        UUID drina = area("Drina", b);
        UUID daily = product(adminA, adminARole, "Dnevna", "20", null, DAY, null, false, vrbas, una);
        product(adminB, adminBRole, "Dnevna B", "10", null, DAY, null, false, drina);
        UUID marko = verified(operatorA, operatorARole, "Marko", "Šarić");
        UUID ana = verified(operatorA, operatorARole, "Ana", "Kovač");
        var permit = requests.issue(caller(operatorA), operatorARole, paidRequest(marko, daily, TODAY, "D-1")).permit();
        requests.issue(caller(operatorA), operatorARole, paidRequest(ana, daily, TODAY, "D-2"));
        bans.publish(caller(adminA), adminARole, new FishingBanRegister.Publish(vrbas, TODAY, TODAY, "Mrijest"));
        bans.publish(caller(adminB), adminBRole, new FishingBanRegister.Publish(drina, TODAY, TODAY, "Mrijest B"));
        UUID angler = user("Ribolovac Marko");
        UUID anglerRole = role(angler, null, "ANGLER");

        // Until the account represents a person, the angler reads nothing.
        assertThat(portal.overview(portalCaller(angler), anglerRole).holder()).isNull();
        UUID link = UUID.randomUUID();
        execute("INSERT INTO people.person_account(id,person_id,user_id,linked_at) VALUES (?,?,?,CURRENT_TIMESTAMP - interval '1 minute')",
                link, marko, angler);

        // Through the angler's own row policies: the permit, its issuer, coverage and the ban of the issuer in it.
        var overview = portal.overview(portalCaller(angler), anglerRole);
        assertThat(overview.holder().firstName()).isEqualTo("Marko");
        assertThat(overview.permits()).singleElement().satisfies(own -> {
            assertThat(own.permit().number()).isEqualTo(permit.number());
            assertThat(own.issuer()).isEqualTo("A");
            assertThat(own.permit().product().areas()).extracting(IssuedPermits.AreaView::name).containsExactly("Una", "Vrbas");
            assertThat(own.bans()).singleElement().satisfies(ban -> assertThat(ban.reason()).isEqualTo("Mrijest"));
        });
        assertThatThrownBy(() -> portal.overview(portalCaller(angler), operatorARole)).isInstanceOf(AccessDeniedException.class);

        // The runtime account shows the angler their own person, permit, request and payment, and the public offer of both
        // associations; no other person, request or payment and no staff account, and it writes nothing here.
        try (var connection = runtime.getConnection()) {
            connection.setAutoCommit(false);
            operational(connection, angler, anglerRole);
            assertThat(count(connection, "SELECT count(*) FROM permits.permit")).isEqualTo(1);
            assertThat(count(connection, "SELECT count(*) FROM people.person")).isEqualTo(1);
            assertThat(count(connection, "SELECT count(*) FROM people.person WHERE id = '" + marko + "'")).isEqualTo(1);
            assertThat(count(connection, "SELECT count(*) FROM permits.product_version")).isEqualTo(2);
            assertThat(count(connection, "SELECT count(*) FROM permits.product_version_area")).isEqualTo(3);
            assertThat(count(connection, "SELECT count(*) FROM waters.fishing_area")).isEqualTo(3);
            assertThat(count(connection, "SELECT count(*) FROM waters.area_jurisdiction")).isEqualTo(3);
            assertThat(count(connection, "SELECT count(*) FROM organizations.organization")).isEqualTo(2);
            assertThat(count(connection, "SELECT count(*) FROM rules.fishing_ban")).isEqualTo(2);
            for (String table : List.of("permits.permit_request", "billing.obligation", "people.person_registration")) {
                assertThat(count(connection, "SELECT count(*) FROM " + table)).as(table).isEqualTo(1);
                assertThat(count(connection, "SELECT count(*) FROM " + table + " WHERE person_id = '" + marko + "'")).as(table).isEqualTo(1);
            }
            assertThat(count(connection, "SELECT count(*) FROM billing.payment")).isEqualTo(1);
            assertThat(count(connection, "SELECT count(*) FROM access.application_user WHERE id <> '" + angler + "'")).isZero();
            for (String table : List.of("permits.permit_number", "billing.refund", "people.identity_verification", "people.person_event",
                    "membership.membership", "access.territorial_authorization"))
                assertThat(count(connection, "SELECT count(*) FROM " + table)).as(table).isZero();
            try (var q = connection.createStatement()) {
                assertThat(q.executeUpdate("UPDATE permits.permit SET revocation_reason = 'Sam'")).isZero();
                assertThat(q.executeUpdate("UPDATE people.person SET email = 'marko@example.test'")).isZero();
            }
            refused(connection, "42501", "INSERT INTO waters.fishing_area(id,name) VALUES ('" + UUID.randomUUID() + "','Nova')");
            connection.rollback();
        }
        // The role must be the one chosen for the transaction; the identity alone reads nothing.
        try (var connection = runtime.getConnection()) {
            connection.setAutoCommit(false);
            operational(connection, angler, operatorARole);
            assertThat(count(connection, "SELECT count(*) FROM permits.permit")).isZero();
            assertThat(count(connection, "SELECT count(*) FROM people.person")).isZero();
            connection.rollback();
        }

        // An ended link no longer shows the person's permits.
        execute("UPDATE people.person_account SET ended_at = CURRENT_TIMESTAMP WHERE id = ?", link);
        assertThat(portal.overview(portalCaller(angler), anglerRole).permits()).isEmpty();
        try (var connection = runtime.getConnection()) {
            connection.setAutoCommit(false);
            operational(connection, angler, anglerRole);
            assertThat(count(connection, "SELECT count(*) FROM permits.permit")).isZero();
            assertThat(count(connection, "SELECT count(*) FROM people.person")).isZero();
            connection.rollback();
        }
    }

    @Test
    void rowPoliciesAndTheTriggerAllowOnlyOneRevocationByTheAdministrator() throws Exception {
        UUID vrbas = area("Vrbas", a);
        UUID daily = product(adminA, adminARole, "Dnevna", "20", null, DAY, null, false, vrbas);
        UUID request = paidRequest(verified(operatorA, operatorARole, "Marko", "Šarić"), daily, TODAY.plusDays(1), "D-1");
        UUID permit = requests.issue(caller(operatorA), operatorARole, request).permit().id();
        String revoke = "UPDATE permits.permit SET revoked_at = %s, revoked_by_id = '%s', revocation_reason = 'Greška' WHERE id = '" + permit + "'";

        try (var connection = runtime.getConnection()) {
            connection.setAutoCommit(false);
            // An operator of the issuer and the administrator of another association do not revoke.
            for (var actor : List.of(List.of(operatorA, operatorARole), List.of(adminB, adminBRole))) {
                operational(connection, actor.get(0), actor.get(1));
                try (var q = connection.createStatement()) { assertThat(q.executeUpdate(revoke.formatted("CURRENT_TIMESTAMP", actor.get(1)))).isZero(); }
                connection.rollback();
            }
            // The administrator revokes now and in their own name only, without changing the permit, and once.
            for (String forbidden : List.of(revoke.formatted("CURRENT_TIMESTAMP", operatorARole),
                    revoke.formatted("CURRENT_TIMESTAMP - interval '1 hour'", adminARole),
                    "UPDATE permits.permit SET ends_at = ends_at + interval '1 day' WHERE id = '" + permit + "'",
                    "DELETE FROM permits.permit WHERE id = '" + permit + "'")) {
                operational(connection, adminA, adminARole);
                try (var q = connection.createStatement()) {
                    assertThatThrownBy(() -> q.executeUpdate(forbidden)).as(forbidden).isInstanceOf(SQLException.class)
                            .satisfies(e -> assertThat(((SQLException) e).getSQLState()).isIn("42501", "23514"));
                }
                connection.rollback();
            }
            operational(connection, adminA, adminARole);
            try (var q = connection.createStatement()) {
                assertThat(q.executeUpdate(revoke.formatted("CURRENT_TIMESTAMP", adminARole))).isEqualTo(1);
                assertThatThrownBy(() -> q.executeUpdate(revoke.formatted("CURRENT_TIMESTAMP", adminARole))).isInstanceOf(SQLException.class)
                        .satisfies(e -> assertThat(((SQLException) e).getSQLState()).isEqualTo("42501"));
            }
            connection.rollback();
        }
        // Not even the schema owner changes the content when revoking, or writes a permit that is revoked from the start.
        assertSqlState("42501", () -> execute("UPDATE permits.permit SET revoked_at = CURRENT_TIMESTAMP, revoked_by_id = ?, revocation_reason = 'Greška',"
                + " amount = 1 WHERE id = ?", adminARole, permit));
        assertSqlState("42501", () -> execute("UPDATE permits.permit SET revoked_at = CURRENT_TIMESTAMP, revoked_by_id = ?, revocation_reason = 'Greška'"
                + " WHERE id = ?", wardenARole, permit));
        assertSqlState("23514", () -> execute("UPDATE permits.permit SET revoked_at = CURRENT_TIMESTAMP, revoked_by_id = ? WHERE id = ?", adminARole, permit));
        assertThat(count(owner, "SELECT count(*) FROM permits.permit WHERE id = '" + permit + "' AND revoked_at IS NULL")).isEqualTo(1);
    }

    @Test
    void administratorReplacesAndRefundsWithRuntimeAccountAndOneRefundAtATime() throws Exception {
        UUID vrbas = area("Vrbas", a);
        UUID daily = product(adminA, adminARole, "Dnevna", "20", null, DAY, null, false, vrbas);
        UUID marko = verified(operatorA, operatorARole, "Marko", "Šarić");
        UUID request = paidRequest(marko, daily, TODAY.plusDays(1), "D-1");
        var original = requests.issue(caller(operatorA), operatorARole, request).permit();

        // The corrected name is checked again, then carried onto a replacement on the same request and payment.
        var person = people.get(caller(operatorA), operatorARole, marko).person();
        person = people.update(caller(operatorA), operatorARole, marko, new PersonRegistry.Update(person.version(), "Mirko", "Šarić",
                person.birthDate(), "BA", null, null, "Greška u imenu")).person();
        people.verifyIdentity(caller(operatorA), operatorARole, marko, new PersonRegistry.Verify(person.version(), VerificationMethod.ID_CARD, null));
        assertThatThrownBy(() -> permits.replace(caller(operatorA), operatorARole, original.id(), new IssuedPermits.Replace("Ispravka imena")))
                .isInstanceOf(AccessDeniedException.class);
        var replacement = permits.replace(caller(adminA), adminARole, original.id(), new IssuedPermits.Replace("Ispravka imena"));
        assertThat(replacement.permit().holder()).isEqualTo("Mirko Šarić");
        assertThat(replacement.replaces().id()).isEqualTo(original.id());
        assertThat(count(owner, "SELECT count(*) FROM permits.permit o JOIN permits.permit n ON n.replaces_id = o.id"
                + " WHERE o.id = '" + original.id() + "' AND o.revoked_at = n.issued_at AND o.revoked_by_id = n.issued_by_id"
                + " AND o.revocation_reason = 'Ispravka imena' AND n.request_id = o.request_id AND n.ends_at = o.ends_at"
                + " AND n.starts_at = o.starts_at AND n.revoked_at IS NULL AND n.holder_first_name = 'Mirko'")).isEqualTo(1);
        assertThat(permits.check(caller(operatorA), operatorARole, original.number(), vrbas, null).message())
                .contains("Zamijenjena je dozvolom " + replacement.permit().number());

        // Of two administrators asking for the same money back at once, one records the refund.
        long version = requests.get(caller(adminA), adminARole, request).request().version();
        var start = new CountDownLatch(1);
        var pool = Executors.newFixedThreadPool(2);
        var asked = new ArrayList<PermitRequests.Details>();
        try {
            var attempts = new ArrayList<Future<PermitRequests.Details>>();
            for (String reason : List.of("Odustao", "Bolest"))
                attempts.add(pool.submit(() -> { start.await(); return refunds.ask(caller(adminA), adminARole, request, new PermitRefunds.Ask(version, reason)); }));
            start.countDown();
            for (var attempt : attempts) {
                try { asked.add(attempt.get(30, TimeUnit.SECONDS)); }
                catch (ExecutionException e) { assertThat(e.getCause()).isInstanceOf(IllegalStateException.class).hasMessageContaining("već zatražen"); }
            }
        } finally {
            pool.shutdownNow();
        }
        assertThat(asked).hasSize(1);
        assertThat(count(owner, "SELECT count(*) FROM billing.refund WHERE organization_id = '" + a + "'")).isEqualTo(1);
        var refund = asked.get(0).settlement().refunds().get(0);
        String reason = refund.reason();

        // Approval revokes the replacement in force; the payout closes the obligation and the request stays issued.
        assertThatThrownBy(() -> refunds.approve(caller(operatorA), operatorARole, request, refund.id(), new PermitRefunds.Approve(refund.version())))
                .isInstanceOf(AccessDeniedException.class);
        var approved = refunds.approve(caller(adminA), adminARole, request, refund.id(), new PermitRefunds.Approve(refund.version()));
        assertThat(approved.permit().revocationReason()).isEqualTo(reason);
        var executed = refunds.execute(caller(adminA), adminARole, request, refund.id(),
                new PermitRefunds.Payout(approved.settlement().refunds().get(0).version(), CASH, TODAY, "I-1"));
        assertThat(executed.settlement().state()).isEqualTo(State.CLOSED);
        assertThat(executed.request().status()).isEqualTo(Status.ISSUED);
        assertThat(count(owner, "SELECT count(*) FROM permits.permit WHERE request_id = '" + request + "' AND revoked_at IS NULL")).isZero();
        assertThat(count(owner, "SELECT count(*) FROM billing.refund f JOIN billing.payment p ON p.id = f.payment_id"
                + " JOIN billing.obligation o ON o.id = p.obligation_id WHERE f.status = 'EXECUTED' AND f.amount = p.amount"
                + " AND f.executed_by_id = '" + adminARole + "' AND p.reversed_at IS NULL AND o.outcome = 'CLOSED'"
                + " AND o.decided_by_id = '" + adminARole + "' AND o.decision_reason = '" + reason + "'")).isEqualTo(1);

        // A paid request whose permit was never issued is closed without issue; the operator of B sees no refund of A.
        UUID unissued = paidRequest(marko, daily, TODAY.plusDays(3), "D-2");
        var second = refunds.ask(caller(adminA), adminARole, unissued,
                new PermitRefunds.Ask(requests.get(caller(adminA), adminARole, unissued).request().version(), "Pogrešan dan"));
        var secondRefund = second.settlement().refunds().get(0);
        var secondApproved = refunds.approve(caller(adminA), adminARole, unissued, secondRefund.id(), new PermitRefunds.Approve(secondRefund.version()));
        assertThatThrownBy(() -> refunds.execute(caller(adminA), adminARole, unissued, secondRefund.id(),
                new PermitRefunds.Payout(secondApproved.settlement().refunds().get(0).version(), CASH, TODAY, "i-1")))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("Isplatnica");
        var closed = refunds.execute(caller(adminA), adminARole, unissued, secondRefund.id(),
                new PermitRefunds.Payout(secondApproved.settlement().refunds().get(0).version(), CASH, TODAY, "I-2"));
        assertThat(closed.request().status()).isEqualTo(Status.CLOSED_WITHOUT_ISSUE);
        assertThatThrownBy(() -> refunds.ask(caller(adminB), adminBRole, unissued, new PermitRefunds.Ask(0L, "Odustao")))
                .isInstanceOf(EntityNotFoundException.class);
        try (var connection = runtime.getConnection()) {
            connection.setAutoCommit(false);
            operational(connection, operatorB, operatorBRole);
            assertThat(count(connection, "SELECT count(*) FROM billing.refund")).isZero();
            connection.rollback();
            operational(connection, operatorA, operatorARole);
            assertThat(count(connection, "SELECT count(*) FROM billing.refund")).isEqualTo(2);
            connection.rollback();
        }
    }

    @Test
    void rowPoliciesAndTriggersKeepRefundsAndReplacementsInOrder() throws Exception {
        UUID vrbas = area("Vrbas", a);
        UUID daily = product(adminA, adminARole, "Dnevna", "20", null, DAY, null, false, vrbas);
        UUID marko = verified(operatorA, operatorARole, "Marko", "Šarić");
        UUID issued = paidRequest(marko, daily, TODAY.plusDays(1), "D-1");
        UUID permit = requests.issue(caller(operatorA), operatorARole, issued).permit().id();
        UUID unissued = paidRequest(marko, daily, TODAY.plusDays(3), "D-2");
        String paymentOf = "SELECT p.id FROM billing.payment p JOIN permits.permit_request r ON r.obligation_id = p.obligation_id WHERE r.id = '%s'";
        UUID payment = single(paymentOf.formatted(issued));
        UUID unissuedPayment = single(paymentOf.formatted(unissued));
        UUID obligation = single("SELECT obligation_id FROM permits.permit_request WHERE id = '" + issued + "'");
        UUID refund = UUID.randomUUID();
        String askFor = "INSERT INTO billing.refund(id,organization_id,payment_id,amount,status,reason,requested_by_id,requested_at)"
                + " VALUES ('%s','" + a + "','%s',%s,'REQUESTED','Odustao','%s',CURRENT_TIMESTAMP)";
        String ask = askFor.replace("','%s',%s,'REQUESTED'", "','" + payment + "',%s,'REQUESTED'");
        String step = "UPDATE billing.refund SET status = '%s', decided_by_id = '%s', decided_at = CURRENT_TIMESTAMP, version = version + 1 WHERE id = '" + refund + "'";
        String payout = "UPDATE billing.refund SET status = 'EXECUTED', method = 'CASH', paid_on = %s, reference = 'I-1', executed_by_id = '%s',"
                + " executed_at = CURRENT_TIMESTAMP, version = version + 1 WHERE id = '" + refund + "'";
        String today = "(CURRENT_TIMESTAMP AT TIME ZONE 'Europe/Sarajevo')::date";
        String revoke = "UPDATE permits.permit SET revoked_at = CURRENT_TIMESTAMP, revoked_by_id = '" + adminARole + "', revocation_reason = '%s' WHERE id = '%s'";
        String closeObligation = "UPDATE billing.obligation SET outcome = 'CLOSED', decided_by_id = '%s', decided_at = CURRENT_TIMESTAMP,"
                + " decision_reason = 'Povrat', version = version + 1 WHERE id = '" + obligation + "'";
        String closeRequest = "UPDATE permits.permit_request SET status = 'CLOSED_WITHOUT_ISSUE', closed_by_id = '" + adminARole + "',"
                + " closed_at = CURRENT_TIMESTAMP, close_reason = 'Povrat', version = version + 1 WHERE id = '" + unissued + "'";
        String replace = "INSERT INTO permits.permit(id,number,request_id,organization_id,person_id,product_id,product_version_id,"
                + "holder_first_name,holder_last_name,starts_at,ends_at,amount,issued_by_id,issued_at,replaces_id)"
                + " SELECT gen_random_uuid(),'%s',p.request_id,p.organization_id,p.person_id,p.product_id,p.product_version_id,'%s',p.holder_last_name,"
                + " greatest(p.starts_at, CURRENT_TIMESTAMP),p.ends_at,p.amount,'%s',CURRENT_TIMESTAMP,p.id FROM permits.permit p WHERE p.id = '" + permit + "'";

        try (var connection = runtime.getConnection()) {
            connection.setAutoCommit(false);
            // Only the administrator of the association asks for a refund, in their own name and for the full payment. The
            // trigger runs before the row policy, so a refund out of place is refused as invalid.
            operational(connection, operatorA, operatorARole);
            refused(connection, "23514", ask.formatted(UUID.randomUUID(), 20, operatorARole));
            refused(connection, "23514", ask.formatted(UUID.randomUUID(), 20, adminARole));
            connection.rollback();
            operational(connection, adminB, adminBRole);
            refused(connection, "23514", ask.formatted(UUID.randomUUID(), 20, adminBRole));
            refused(connection, "23514", ask.formatted(UUID.randomUUID(), 20, adminARole));
            connection.rollback();
            operational(connection, adminA, adminARole);
            refused(connection, "23514", ask.formatted(UUID.randomUUID(), 10, adminARole));
            try (var q = connection.createStatement()) { assertThat(q.executeUpdate(ask.formatted(refund, 20, adminARole))).isEqualTo(1); }
            // KP-18: one refund of a payment at a time; the request never changes and nothing is deleted.
            refused(connection, "23505", ask.formatted(UUID.randomUUID(), 20, adminARole));
            refused(connection, "42501", "UPDATE billing.refund SET amount = 10 WHERE id = '" + refund + "'");
            refused(connection, "42501", "UPDATE billing.refund SET reason = 'Drugo' WHERE id = '" + refund + "'");
            refused(connection, "42501", "DELETE FROM billing.refund WHERE id = '" + refund + "'");
            refused(connection, "42501", "UPDATE billing.payment SET reversed_at = CURRENT_TIMESTAMP, reversed_by_id = '" + adminARole
                    + "', reversal_reason = 'Greška' WHERE id = '" + payment + "'");
            // A permit is not issued while the money of its request is being asked back.
            try (var q = connection.prepareStatement(INSERT_PERMIT)) {
                q.setObject(1, UUID.randomUUID()); q.setString(2, "2099-000001"); q.setString(3, "Marko"); q.setObject(4, adminARole); q.setObject(5, unissued);
                var savepoint = connection.setSavepoint();
                assertThat(q.executeUpdate()).isEqualTo(1);
                connection.rollback(savepoint);
                try (var other = connection.createStatement()) {
                    assertThat(other.executeUpdate(askFor.formatted(UUID.randomUUID(), unissuedPayment, 20, adminARole))).isEqualTo(1);
                }
                savepoint = connection.setSavepoint();
                assertThatThrownBy(q::executeUpdate).isInstanceOf(SQLException.class).satisfies(e -> assertThat(((SQLException) e).getSQLState()).isEqualTo("23514"));
                connection.rollback(savepoint);
            }
            // ODL-14: approved only once the permit is revoked; a payout is recorded after approval only.
            refused(connection, "42501", step.formatted("APPROVED", adminARole));
            refused(connection, "42501", payout.formatted(today, adminARole));
            refused(connection, "42501", closeObligation.formatted(adminARole));
            try (var q = connection.createStatement()) { assertThat(q.executeUpdate(revoke.formatted("Odustao", permit))).isEqualTo(1); }
            refused(connection, "42501", step.formatted("APPROVED", adminBRole));
            refused(connection, "42501", step.formatted("APPROVED", operatorARole));
            operational(connection, operatorA, operatorARole);
            try (var q = connection.createStatement()) { assertThat(q.executeUpdate(step.formatted("APPROVED", operatorARole))).isZero(); }
            operational(connection, adminA, adminARole);
            try (var q = connection.createStatement()) { assertThat(q.executeUpdate(step.formatted("APPROVED", adminARole))).isEqualTo(1); }
            refused(connection, "42501", step.formatted("REJECTED", adminARole));
            // The money is returned no later than today and not before it was collected; then the obligation closes.
            refused(connection, "42501", payout.formatted(today + " + 1", adminARole));
            refused(connection, "42501", payout.formatted(today + " - 1", adminARole));
            refused(connection, "42501", closeObligation.formatted(adminARole));
            try (var q = connection.createStatement()) { assertThat(q.executeUpdate(payout.formatted(today, adminARole))).isEqualTo(1); }
            refused(connection, "42501", payout.formatted(today, adminARole).replace("'I-1'", "'I-2'"));
            refused(connection, "42501", closeObligation.formatted(operatorARole));
            try (var q = connection.createStatement()) { assertThat(q.executeUpdate(closeObligation.formatted(adminARole))).isEqualTo(1); }
            connection.rollback();

            // DOZ-05: a request without a permit is closed without issue only after the refund of its payment.
            operational(connection, adminA, adminARole);
            refused(connection, "42501", closeRequest);
            connection.rollback();

            // DOZ-12: a replacement follows the revocation of the same moment, by the administrator, under a corrected name.
            operational(connection, adminA, adminARole);
            try (var q = connection.createStatement()) { assertThat(q.executeUpdate(revoke.formatted("Ispravka imena", permit))).isEqualTo(1); }
            refused(connection, "23514", replace.formatted("2099-000001", "Marko", adminARole));
            connection.rollback();
        }
        // The corrected name, checked again.
        var person = people.get(caller(operatorA), operatorARole, marko).person();
        person = people.update(caller(operatorA), operatorARole, marko, new PersonRegistry.Update(person.version(), "Mirko", "Šarić",
                person.birthDate(), "BA", null, null, "Greška u imenu")).person();
        people.verifyIdentity(caller(operatorA), operatorARole, marko, new PersonRegistry.Verify(person.version(), VerificationMethod.ID_CARD, null));
        try (var connection = runtime.getConnection()) {
            connection.setAutoCommit(false);
            operational(connection, adminA, adminARole);
            refused(connection, "23514", replace.formatted("2099-000001", "Mirko", adminARole));
            try (var q = connection.createStatement()) { assertThat(q.executeUpdate(revoke.formatted("Ispravka imena", permit))).isEqualTo(1); }
            refused(connection, "23514", replace.formatted("2099-000001", "Mirko", operatorARole));
            refused(connection, "23514", replace.formatted("2099-000001", "Mirko", adminARole).replace("p.ends_at,p.amount", "p.ends_at + interval '1 day',p.amount"));
            refused(connection, "23514", replace.formatted("2099-000001", "Mirko", adminARole).replace("greatest(p.starts_at, CURRENT_TIMESTAMP)", "CURRENT_TIMESTAMP"));
            // The first permit of a request that was already issued is not written again.
            try (var q = connection.prepareStatement(INSERT_PERMIT)) {
                q.setObject(1, UUID.randomUUID()); q.setString(2, "2099-000002"); q.setString(3, "Mirko"); q.setObject(4, adminARole); q.setObject(5, issued);
                var savepoint = connection.setSavepoint();
                assertThatThrownBy(q::executeUpdate).isInstanceOf(SQLException.class).satisfies(e -> assertThat(((SQLException) e).getSQLState()).isEqualTo("23514"));
                connection.rollback(savepoint);
            }
            try (var q = connection.createStatement()) { assertThat(q.executeUpdate(replace.formatted("2099-000001", "Mirko", adminARole))).isEqualTo(1); }
            // A permit is replaced once, and a request has one permit in force; whichever constraint is checked first refuses.
            refused(connection, "23505|23P01", replace.formatted("2099-000002", "Mirko", adminARole));
            connection.rollback();
        }
        assertThat(count(owner, "SELECT count(*) FROM billing.refund WHERE organization_id = '" + a + "'")).isZero();
        assertThat(count(owner, "SELECT count(*) FROM permits.permit WHERE request_id = '" + issued + "' AND revoked_at IS NULL")).isEqualTo(1);
        // Not even the schema owner approves a refund while the permit is in force or closes a request without its refund.
        execute(ask.formatted(refund, 20, adminARole));
        assertSqlState("42501", () -> execute(step.formatted("APPROVED", adminARole)));
        assertSqlState("42501", () -> execute(closeRequest));
    }

    /** Runs a statement that must fail with the state, or one of the states separated by |, and goes on as before it. */
    private void refused(Connection connection, String state, String sql) throws SQLException {
        var savepoint = connection.setSavepoint();
        try (var q = connection.createStatement()) {
            assertThatThrownBy(() -> q.executeUpdate(sql)).as(sql).isInstanceOf(SQLException.class)
                    .satisfies(e -> assertThat(((SQLException) e).getSQLState()).as(sql).isIn((Object[]) state.split("\\|")));
        } finally {
            connection.rollback(savepoint);
        }
    }
    private Callable<String> issue(CountDownLatch start, UUID request, UUID user, UUID assignment) {
        return () -> {
            start.await();
            return requests.issue(caller(user), assignment, request).permit().number();
        };
    }
    private UUID paidRequest(UUID person, UUID product, LocalDate firstDay, String receipt) {
        var entered = requests.create(caller(operatorA), operatorARole, new Submit(person, product, firstDay, firstDay));
        UUID id = entered.request().id();
        requests.approve(caller(operatorA), operatorARole, id, new PermitRequests.Confirm(entered.request().version()));
        String amount = entered.request().amount();
        requests.pay(caller(operatorA), operatorARole, id, UUID.randomUUID(), new RecordPayment(CASH, amount, TODAY, receipt, null));
        return id;
    }
    private void insertPermit(UUID request, String number, String firstName, UUID issuer) throws SQLException {
        execute(INSERT_PERMIT, UUID.randomUUID(), number, firstName, issuer, request);
    }
    private UUID product(UUID admin, UUID assignment, String name, String price, String exemptionBasis, Duration duration, Integer maxDays,
            boolean membershipRequired, UUID... areas) {
        var created = catalog.create(caller(admin), assignment, new Draft(null, name, STANDARD, membershipRequired, price, exemptionBasis,
                duration, maxDays, TODAY, null, null, List.of(areas)));
        catalog.publish(caller(admin), assignment, created.id(), new Confirm(created.versions().get(0).version()));
        return created.id();
    }
    private UUID verified(UUID staff, UUID assignment, String firstName, String lastName) {
        var person = people.register(caller(staff), assignment, new PersonRegistry.Register(firstName, lastName, LocalDate.of(1990, 5, 17), "BA", null, null, false)).person();
        people.verifyIdentity(caller(staff), assignment, person.id(), new PersonRegistry.Verify(person.version(), VerificationMethod.ID_CARD, null));
        return person.id();
    }
    private UUID area(String name, UUID organization) throws SQLException {
        UUID id = UUID.randomUUID(); areas.add(id);
        execute("INSERT INTO waters.fishing_area(id,name) VALUES (?,?)", id, name);
        execute("INSERT INTO waters.area_jurisdiction(id,area_id,organization_id,valid_from,valid_until,basis) VALUES (?,?,?,?,NULL,'Rješenje 1/2026')",
                UUID.randomUUID(), id, organization, Timestamp.from(TODAY.minusYears(1).atStartOfDay(ZONE).toInstant()));
        return id;
    }
    private OperationalAccess.Caller caller(UUID id) { return new OperationalAccess.Caller(ISSUER, id.toString()); }
    private PortalAccounts.Caller portalCaller(UUID id) { return new PortalAccounts.Caller(ISSUER, id.toString(), null, false, null); }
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
    private UUID single(String sql) throws SQLException {
        try (var q = owner.createStatement(); var rows = q.executeQuery(sql)) { rows.next(); return rows.getObject(1, UUID.class); }
    }
    private int count(Connection c, String sql) throws SQLException {
        try (var q = c.createStatement(); var rows = q.executeQuery(sql)) { rows.next(); return rows.getInt(1); }
    }
    private void assertSqlState(String state, SqlAction action) {
        assertThatThrownBy(action::run).isInstanceOf(SQLException.class).satisfies(e -> assertThat(((SQLException) e).getSQLState()).isEqualTo(state));
    }
    @FunctionalInterface private interface SqlAction { void run() throws SQLException; }
}
