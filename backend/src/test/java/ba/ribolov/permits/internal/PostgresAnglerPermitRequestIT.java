package ba.ribolov.permits.internal;

import ba.ribolov.access.api.OperationalAccess;
import ba.ribolov.access.api.PortalAccounts;
import ba.ribolov.access.internal.application.AccessContextService;
import ba.ribolov.billing.api.PermitCharges.RecordPayment;
import ba.ribolov.billing.model.Obligation.State;
import ba.ribolov.inbox.internal.AnglerInbox;
import ba.ribolov.inbox.internal.AnglerEmailDelivery;
import ba.ribolov.notifications.api.EmailDelivery;
import ba.ribolov.permits.internal.application.IssuedPermits;
import ba.ribolov.people.internal.application.PersonRegistry;
import ba.ribolov.people.internal.application.SelfRegistration;
import ba.ribolov.people.model.VerificationMethod;
import ba.ribolov.permits.internal.application.AnglerPermitRequests;
import ba.ribolov.permits.internal.application.AnglerPermitRequests.Submit;
import ba.ribolov.permits.internal.application.AnglerPermitRequests.Withdraw;
import ba.ribolov.permits.internal.application.PermitCatalog;
import ba.ribolov.permits.internal.application.PermitRequestExpiry;
import ba.ribolov.permits.internal.application.PermitRequests;
import ba.ribolov.permits.internal.application.PermitRequests.Close;
import ba.ribolov.permits.internal.domain.PermitRequest.Status;
import ba.ribolov.permits.internal.domain.ProductVersion.Duration;
import ba.ribolov.permits.internal.domain.ProductVersion.Purpose;
import jakarta.persistence.EntityNotFoundException;
import java.sql.*;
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
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.support.TransactionTemplate;
import static org.mockito.Mockito.*;
import static ba.ribolov.billing.model.Payment.Method.BANK_TRANSFER;
import static org.assertj.core.api.Assertions.*;

/** Requests that anglers send from the portal, through the runtime account and its row policies. */
@SpringBootTest(properties = {
        "spring.datasource.url=${IT_DATABASE_URL}", "spring.datasource.username=${IT_DATABASE_USERNAME}",
        "spring.datasource.password=${IT_DATABASE_PASSWORD}", "spring.flyway.enabled=true",
        "spring.flyway.url=${IT_DATABASE_URL}", "spring.flyway.user=${IT_MIGRATION_USERNAME}",
        "spring.flyway.password=${IT_MIGRATION_PASSWORD}", "spring.jpa.hibernate.ddl-auto=validate",
        "ribolov.database.identity-context=true"
})
@ActiveProfiles("test")
class PostgresAnglerPermitRequestIT {
    private static final String ISSUER = "https://identity.example.test";
    private static final ZoneId ZONE = ZoneId.of("Europe/Sarajevo");
    private static final LocalDate TODAY = LocalDate.now(ZONE);
    @Autowired AnglerPermitRequests portal;
    @Autowired AnglerInbox inbox;
    @Autowired AnglerEmailDelivery delivery;
    @Autowired TransactionTemplate transactions;
    @MockitoBean EmailDelivery mail;
    @Autowired IssuedPermits permits;
    @Autowired PermitRequests requests;
    @Autowired PermitRequestExpiry expiry;
    @Autowired PermitCatalog catalog;
    @Autowired PersonRegistry people;
    @Autowired SelfRegistration registration;
    @Autowired AccessContextService contexts;
    @Autowired DataSource runtime;
    private Connection owner;
    private final List<UUID> organizations = new ArrayList<>();
    private final List<String> subjects = new ArrayList<>();
    private UUID a, b, area, daily, foreign;
    private Account admin, operator, operatorB, marko, ana;

    private record Account(String subject, UUID role) {
        OperationalAccess.Caller staff() { return new OperationalAccess.Caller(ISSUER, subject); }
        PortalAccounts.Caller angler() { return new PortalAccounts.Caller(ISSUER, subject, subject + "@example.test", true, subject); }
    }

    @BeforeEach
    void fixtures() throws Exception {
        owner = DriverManager.getConnection(System.getenv("IT_DATABASE_URL"), System.getenv("IT_MIGRATION_USERNAME"), System.getenv("IT_MIGRATION_PASSWORD"));
        a = organization("Udruženje A"); b = organization("Udruženje B");
        execute("UPDATE organizations.organization SET payment_instructions = 'Račun 555-1, svrha: dozvola' WHERE id = ?", a);
        admin = staff(a, "ASSOCIATION_ADMIN"); operator = staff(a, "OPERATOR"); operatorB = staff(b, "OPERATOR");
        var adminB = staff(b, "ASSOCIATION_ADMIN");
        area = area(a);
        daily = product(admin, area);
        foreign = product(adminB, area(b));
        marko = angler("Marko", "Šarić"); ana = angler("Ana", "Babić");
    }
    @AfterEach
    void cleanup() throws Exception {
        if (owner == null) return;
        try {
            for (UUID id : organizations) {
                execute("DELETE FROM notifications.angler_email WHERE contact_id IN (SELECT c.id FROM notifications.angler_contact c"
                        + " JOIN people.person_account a ON a.id = c.account_id JOIN people.person_registration r ON r.person_id = a.person_id"
                        + " WHERE r.organization_id = ?)", id);
                execute("DELETE FROM notifications.notification_read WHERE account_id IN (SELECT a.id FROM people.person_account a"
                        + " JOIN people.person_registration r ON r.person_id = a.person_id WHERE r.organization_id = ?)", id);
                for (String table : List.of("permits.permit", "permits.permit_request", "billing.refund", "billing.payment", "billing.obligation"))
                    execute("DELETE FROM " + table + " WHERE organization_id = ?", id);
                execute("DELETE FROM permits.product_version_area WHERE version_id IN (SELECT v.id FROM permits.product_version v"
                        + " JOIN permits.permit_product p ON p.id = v.product_id WHERE p.organization_id = ?)", id);
                execute("DELETE FROM permits.product_version WHERE product_id IN (SELECT id FROM permits.permit_product WHERE organization_id = ?)", id);
                execute("DELETE FROM permits.permit_product WHERE organization_id = ?", id);
                execute("DELETE FROM people.person_event WHERE organization_id = ?", id);
                execute("DELETE FROM people.identity_verification WHERE person_id IN (SELECT person_id FROM people.person_registration"
                        + " WHERE organization_id = ?)", id);
                execute("DELETE FROM people.person_registration WHERE organization_id = ?", id);
                execute("WITH gone AS (DELETE FROM waters.area_jurisdiction WHERE organization_id = ? RETURNING area_id)"
                        + " SELECT count(*) FROM gone", id);
            }
            execute("DELETE FROM permits.permit_number WHERE NOT EXISTS (SELECT 1 FROM permits.permit)");
            execute("DELETE FROM waters.fishing_area f WHERE f.name LIKE 'IT portal %' AND NOT EXISTS (SELECT 1 FROM waters.area_jurisdiction j WHERE j.area_id = f.id)");
            for (String subject : subjects) {
                execute("DELETE FROM people.person_account WHERE person_id IN (SELECT id FROM people.person WHERE email = ?)", subject + "@example.test");
                execute("DELETE FROM people.person WHERE email = ?", subject + "@example.test");
                execute("DELETE FROM access.role_assignment WHERE user_id IN (SELECT id FROM access.application_user WHERE subject = ?)", subject);
                execute("DELETE FROM access.application_user WHERE subject = ?", subject);
            }
            for (UUID id : organizations) execute("DELETE FROM organizations.organization WHERE id = ?", id);
        } finally { owner.close(); organizations.clear(); subjects.clear(); }
    }

    @Test
    void requestIntroducesThePersonAndIsFollowedUntilThePermit() throws Exception {
        assertThat(portal.overview(marko.angler(), marko.role()).requests()).isEmpty();
        var quote = portal.preview(marko.angler(), marko.role(), submit());
        assertThat(quote.amount()).isEqualTo("10.00");
        assertThat(count("SELECT count(*) FROM people.person_registration WHERE organization_id = '" + a + "'")).as("A preview introduces nobody").isZero();
        var sent = portal.create(marko.angler(), marko.role(), submit());
        assertThat(sent.status()).isEqualTo(Status.SUBMITTED);
        assertThat(sent.withdrawable()).isTrue();
        assertThat(count("SELECT count(*) FROM people.person_event WHERE action = 'SELF_REGISTERED' AND organization_id = '" + a + "'")).isEqualTo(1);
        assertThatThrownBy(() -> portal.create(marko.angler(), marko.role(), submit())).isInstanceOf(IllegalStateException.class).hasMessageContaining("Već imate");

        // Only the person and the staff of the association see the request.
        assertThatThrownBy(() -> portal.get(ana.angler(), ana.role(), sent.id())).isInstanceOf(EntityNotFoundException.class);
        assertThatThrownBy(() -> portal.get(ana.angler(), marko.role(), sent.id())).isInstanceOf(AccessDeniedException.class);
        assertThatThrownBy(() -> requests.get(operatorB.staff(), operatorB.role(), sent.id())).isInstanceOf(EntityNotFoundException.class);
        var entered = requests.get(operator.staff(), operator.role(), sent.id());
        assertThat(entered.blockers()).singleElement().asString().contains("Identitet osobe nije provjeren");
        assertThat(entered.submittedBy()).isNotBlank();

        approve(sent.id(), true);
        var approved = portal.get(marko.angler(), marko.role(), sent.id());
        assertThat(approved.status()).isEqualTo(Status.APPROVED);
        assertThat(approved.payment()).isEqualTo(State.UNSETTLED);
        assertThat(approved.paymentDueAt()).isNotNull();
        assertThat(approved.paymentInstructions()).contains("555-1");
        assertThat(approved.withdrawable()).isFalse();
        assertThat(requests.unissued(operator.staff(), operator.role())).isEmpty();

        pay(sent.id(), TODAY);
        assertThat(requests.unissued(operator.staff(), operator.role())).singleElement().satisfies(paid -> {
            assertThat(paid.request().id()).isEqualTo(sent.id());
            assertThat(paid.paidOn()).isEqualTo(TODAY);
            assertThat(paid.blockers()).isEmpty();
        });
        assertThat(requests.unissued(operatorB.staff(), operatorB.role())).isEmpty();
        assertThat(portal.get(marko.angler(), marko.role(), sent.id()).payment()).isEqualTo(State.SETTLED);
        var issued = requests.issue(operator.staff(), operator.role(), sent.id());
        var own = portal.overview(marko.angler(), marko.role()).requests();
        assertThat(own).singleElement().satisfies(request -> {
            assertThat(request.status()).isEqualTo(Status.ISSUED);
            assertThat(request.permitNumber()).isEqualTo(issued.permit().number());
        });
        assertThat(requests.unissued(operator.staff(), operator.role())).isEmpty();
    }

    @Test
    void mailRetriesWithoutReissuingAndUsesOnlyTheVerifiedAddress() throws Exception {
        var sent = portal.create(marko.angler(), marko.role(), submit());
        approve(sent.id(), true);
        var operation = UUID.randomUUID();
        var payment = new RecordPayment(BANK_TRANSFER, "10", TODAY, "bank-private", "private notes");
        requests.pay(operator.staff(), operator.role(), sent.id(), operation, payment);
        requests.pay(operator.staff(), operator.role(), sent.id(), operation, payment);
        var issued = requests.issue(operator.staff(), operator.role(), sent.id()).permit();
        verifyNoInteractions(mail);
        assertThat(count("SELECT count(*) FROM notifications.angler_email")).isEqualTo(2);

        try (var c = runtime.getConnection()) {
            c.setAutoCommit(false);
            act(c, marko);
            try (var q = c.createStatement(); var rows = q.executeQuery("SELECT (SELECT count(*) FROM notifications.angler_email),"
                    + " (SELECT count(*) FROM notifications.angler_contact)")) {
                rows.next();
                assertThat(rows.getInt(1)).isZero();
                assertThat(rows.getInt(2)).isZero();
            }
            refused(c, "INSERT INTO notifications.angler_email DEFAULT VALUES");
            refused(c, "UPDATE notifications.angler_contact SET email = 'wrong@example.test'");
            c.rollback();
        }

        var address = marko.angler().email();
        assertThat(delivery.deliverNext()).isTrue();
        verify(mail).send(eq(address), eq("Ribolov – Evidentirana je uplata za dozvolu"), contains("Moji zahtjevi"));
        doThrow(new IllegalStateException("SMTP unavailable")).doNothing()
                .when(mail).send(eq(address), eq("Ribolov – Dozvola je izdata"), anyString());
        assertThat(delivery.deliverNext()).isTrue();
        assertThat(delivery.deliverNext()).isFalse();
        assertThat(status(sent.id())).isEqualTo("ISSUED");
        assertThat(count("SELECT count(*) FROM notifications.angler_email WHERE attempts = 1 AND sent_at IS NULL"
                + " AND skipped_at IS NULL AND next_attempt_at > CURRENT_TIMESTAMP")).isOne();
        execute("UPDATE notifications.angler_email SET next_attempt_at = CURRENT_TIMESTAMP WHERE permit_id = ?", issued.id());
        try (var pool = Executors.newFixedThreadPool(2)) {
            var first = pool.submit(delivery::deliverNext);
            var second = pool.submit(delivery::deliverNext);
            assertThat(List.of(first.get(30, TimeUnit.SECONDS), second.get(30, TimeUnit.SECONDS))).containsExactlyInAnyOrder(true, false);
        }
        var body = org.mockito.ArgumentCaptor.forClass(String.class);
        verify(mail, times(2)).send(eq(address), eq("Ribolov – Dozvola je izdata"), body.capture());
        assertThat(body.getValue()).contains("http://localhost:5174/oauth2/authorization/keycloak")
                .doesNotContain("Marko", "Šarić", address, issued.number(), ".pdf", "bank-private", "private notes", "10.00");
        assertThat(count("SELECT count(*) FROM permits.permit WHERE request_id = '" + sent.id() + "'")).isOne();
        permits.revoke(admin.staff(), admin.role(), issued.id(), new IssuedPermits.Revoke("Ispravka"));
        assertThat(delivery.deliverNext()).isTrue();
        verify(mail).send(eq(address), eq("Ribolov – Dozvola je opozvana"), argThat(text -> !text.contains("Ispravka")));
        assertThat(delivery.deliverNext()).isFalse();
        assertThat(count("SELECT count(*) FROM notifications.angler_email WHERE sent_at IS NOT NULL")).isEqualTo(3);
    }

    @Test
    void rollbackDoesNotEnqueueAndFiveFailuresStopRetries() throws Exception {
        var sent = portal.create(marko.angler(), marko.role(), submit());
        approve(sent.id(), true);
        transactions.executeWithoutResult(tx -> {
            pay(sent.id(), TODAY);
            tx.setRollbackOnly();
        });
        assertThat(count("SELECT count(*) FROM notifications.angler_email")).isZero();
        pay(sent.id(), TODAY);
        doThrow(new IllegalStateException("test failure")).when(mail).send(anyString(), anyString(), anyString());
        for (int attempt = 1; attempt <= 5; attempt++) {
            assertThat(delivery.deliverNext()).isTrue();
            assertThat(delivery.deliverNext()).isFalse();
            assertThat(count("SELECT count(*) FROM notifications.angler_email WHERE sent_at IS NULL"
                    + " AND skipped_at IS NULL AND attempts = " + attempt)).isOne();
            execute("UPDATE notifications.angler_email SET next_attempt_at = CURRENT_TIMESTAMP WHERE payment_id IN"
                    + " (SELECT id FROM billing.payment WHERE organization_id = ?)", a);
        }
        assertThat(delivery.deliverNext()).isFalse();
        verify(mail, times(5)).send(eq(marko.angler().email()), anyString(), anyString());
        assertThat(portal.get(marko.angler(), marko.role(), sent.id()).payment()).isEqualTo(State.SETTLED);
    }

    @Test
    void queuedMailDoesNotOutliveTheDocumentOrTheAccountLink() throws Exception {
        var sent = portal.create(marko.angler(), marko.role(), submit());
        approve(sent.id(), true);
        pay(sent.id(), TODAY);
        var issued = requests.issue(operator.staff(), operator.role(), sent.id()).permit();
        permits.revoke(admin.staff(), admin.role(), issued.id(), new IssuedPermits.Revoke("Ispravka"));
        assertThat(delivery.deliverNext()).isTrue();
        assertThat(delivery.deliverNext()).isTrue();
        assertThat(count("SELECT count(*) FROM notifications.angler_email WHERE skipped_at IS NOT NULL AND kind = 'PERMIT_ISSUED'")).isOne();
        execute("UPDATE people.person_account SET ended_at = CURRENT_TIMESTAMP WHERE user_id IN"
                + " (SELECT id FROM access.application_user WHERE subject = ?)", marko.subject());
        assertThat(delivery.deliverNext()).isTrue();
        assertThat(delivery.deliverNext()).isFalse();
        verify(mail).send(eq(marko.angler().email()), eq("Ribolov – Evidentirana je uplata za dozvolu"), anyString());
        verifyNoMoreInteractions(mail);
        assertThat(count("SELECT count(*) FROM notifications.angler_email WHERE skipped_at IS NOT NULL")).isEqualTo(2);
    }

    @Test
    void inboxReceiptsArePrivateAndDoNotSwallowNewerEvents() throws Exception {
        var sent = portal.create(marko.angler(), marko.role(), submit());
        approve(sent.id(), true);
        var approved = inbox.overview(marko.angler(), marko.role());
        assertThat(approved.items()).extracting(AnglerInbox.Item::kind).containsExactly(AnglerInbox.Kind.REQUEST_APPROVED);
        var id = approved.items().getFirst().id();
        pay(sent.id(), TODAY);
        var issued = requests.issue(operator.staff(), operator.role(), sent.id()).permit();
        assertThat(inbox.read(marko.angler(), marko.role(), List.of(id)).unread()).isEqualTo(2);
        var items = inbox.overview(marko.angler(), marko.role()).items();
        assertThat(items).filteredOn(i -> !i.read()).extracting(AnglerInbox.Item::kind)
                .containsExactlyInAnyOrder(AnglerInbox.Kind.PERMIT_ISSUED, AnglerInbox.Kind.PERMIT_PAID);
        var ids = items.stream().map(AnglerInbox.Item::id).toList();
        try (var pool = Executors.newFixedThreadPool(2)) {
            var one = pool.submit(() -> inbox.read(marko.angler(), marko.role(), ids));
            var two = pool.submit(() -> inbox.read(marko.angler(), marko.role(), ids));
            assertThat(one.get(30, TimeUnit.SECONDS).unread()).isZero();
            assertThat(two.get(30, TimeUnit.SECONDS).unread()).isZero();
        }
        assertThat(inbox.overview(ana.angler(), ana.role()).items()).isEmpty();
        assertThatThrownBy(() -> inbox.read(ana.angler(), ana.role(), ids)).isInstanceOf(EntityNotFoundException.class);
        try (var c = runtime.getConnection()) {
            c.setAutoCommit(false);
            act(c, marko);
            try (var q = c.createStatement(); var rows = q.executeQuery("SELECT count(*) FROM notifications.notification_read")) {
                rows.next();
                assertThat(rows.getInt(1)).isEqualTo(3);
            }
            refused(c, "DELETE FROM notifications.notification_read");
            act(c, ana);
            try (var q = c.createStatement(); var rows = q.executeQuery("SELECT count(*) FROM notifications.notification_read")) {
                rows.next();
                assertThat(rows.getInt(1)).isZero();
            }
            refused(c, "INSERT INTO notifications.notification_read(id,account_id,kind,request_id,read_at)"
                    + " SELECT gen_random_uuid(),id,'REQUEST_APPROVED','" + sent.id() + "',CURRENT_TIMESTAMP"
                    + " FROM people.person_account WHERE person_id = people.angler_person()");
            c.rollback();
        }
        permits.revoke(admin.staff(), admin.role(), issued.id(), new IssuedPermits.Revoke("Ispravka"));
        assertThat(inbox.overview(marko.angler(), marko.role()).items()).filteredOn(i -> !i.read())
                .extracting(AnglerInbox.Item::kind).containsExactly(AnglerInbox.Kind.PERMIT_REVOKED);
    }

    @Test
    void ownRequestIsWithdrawnOnlyBeforeTheDecision() throws Exception {
        var sent = portal.create(marko.angler(), marko.role(), submit());
        assertThatThrownBy(() -> portal.withdraw(ana.angler(), ana.role(), sent.id(), new Withdraw(sent.version()))).isInstanceOf(EntityNotFoundException.class);
        assertThat(portal.withdraw(marko.angler(), marko.role(), sent.id(), new Withdraw(sent.version())).status()).isEqualTo(Status.CANCELLED);
        assertThat(requests.get(operator.staff(), operator.role(), sent.id()).closedBy()).isNotBlank();
        // Another request may follow, and the person is introduced once.
        var second = portal.create(marko.angler(), marko.role(), submit());
        assertThat(count("SELECT count(*) FROM people.person_registration WHERE organization_id = '" + a + "'")).isEqualTo(1);
        approve(second.id(), true);
        long version = portal.get(marko.angler(), marko.role(), second.id()).version();
        assertThatThrownBy(() -> portal.withdraw(marko.angler(), marko.role(), second.id(), new Withdraw(version))).isInstanceOf(IllegalStateException.class);
        assertThat(portal.create(marko.angler(), marko.role(), new Submit(foreign, TODAY.plusDays(3), null)).organizationId()).isEqualTo(b);
    }

    @Test
    void repeatedClickLeavesOneRequest() throws Exception {
        var start = new CountDownLatch(1);
        try (var pool = Executors.newFixedThreadPool(2)) {
            var attempts = new ArrayList<Future<Boolean>>();
            for (int i = 0; i < 2; i++) attempts.add(pool.submit(() -> {
                start.await();
                try { portal.create(marko.angler(), marko.role(), submit()); return true; } catch (RuntimeException refused) { return false; }
            }));
            start.countDown();
            int sent = 0;
            for (var attempt : attempts) if (attempt.get(30, TimeUnit.SECONDS)) sent++;
            assertThat(sent).isEqualTo(1);
        }
        assertThat(count("SELECT count(*) FROM permits.permit_request WHERE organization_id = '" + a + "'")).isEqualTo(1);
        assertThat(count("SELECT count(*) FROM people.person_registration WHERE organization_id = '" + a + "'")).isEqualTo(1);
    }

    @Test
    void onlyOverdueUnpaidRequestsExpire() throws Exception {
        var overdue = portal.create(marko.angler(), marko.role(), submit());
        approve(overdue.id(), true);
        var paid = portal.create(ana.angler(), ana.role(), submit());
        approve(paid.id(), true);
        pay(paid.id(), TODAY);
        expireAll();
        assertThat(status(overdue.id())).as("The term is still running").isEqualTo("APPROVED");
        passTerm(overdue.id());
        passTerm(paid.id());
        expireAll();
        assertThat(status(overdue.id())).isEqualTo("EXPIRED");
        assertThat(status(paid.id())).isEqualTo("APPROVED");
        var expired = portal.get(marko.angler(), marko.role(), overdue.id());
        assertThat(expired.expiredAt()).isNotNull();
        assertThat(expired.paymentInstructions()).as("Nobody is asked to pay an expired request").isNull();
        assertThat(portal.create(marko.angler(), marko.role(), submit()).status()).as("A new request is possible").isEqualTo(Status.SUBMITTED);

        // Money collected within the term but recorded after it still leads to the permit.
        pay(overdue.id(), TODAY.minusDays(1));
        assertThat(requests.issue(operator.staff(), operator.role(), overdue.id()).request().status()).isEqualTo(Status.ISSUED);
    }

    @Test
    void latePaymentDoesNotIssueAndUnpaidExpiredRequestIsCancelled() throws Exception {
        var late = portal.create(marko.angler(), marko.role(), submit());
        approve(late.id(), true);
        var unpaid = portal.create(ana.angler(), ana.role(), submit());
        approve(unpaid.id(), true);
        passTerm(late.id());
        passTerm(unpaid.id());
        expireAll();
        pay(late.id(), TODAY);
        assertThatThrownBy(() -> requests.issue(operator.staff(), operator.role(), late.id())).isInstanceOf(IllegalStateException.class).hasMessageContaining("poslije roka");
        assertThat(requests.unissued(operator.staff(), operator.role())).singleElement()
                .satisfies(waiting -> assertThat(waiting.blockers()).anyMatch(blocker -> blocker.contains("poslije roka")));
        long version = requests.get(operator.staff(), operator.role(), unpaid.id()).request().version();
        assertThat(requests.cancel(operator.staff(), operator.role(), unpaid.id(), new Close(version, "Nije plaćeno")).request().status()).isEqualTo(Status.CANCELLED);
    }

    @Test
    void rowPoliciesRefuseWhatTheApplicationNeverDoes() throws Exception {
        var sent = portal.create(marko.angler(), marko.role(), submit());
        UUID person = single("SELECT person_id FROM permits.permit_request WHERE id = '" + sent.id() + "'");
        UUID version = single("SELECT product_version_id FROM permits.permit_request WHERE id = '" + sent.id() + "'");
        String insert = "INSERT INTO permits.permit_request(id,version,organization_id,person_id,product_version_id,status,channel,start_mode,first_day,ends_at,amount,submitted_by_id,submitted_at)"
                + " SELECT gen_random_uuid(),0,organization_id,person_id,product_version_id,'SUBMITTED','%s',start_mode,first_day + 1,ends_at + interval '1 day',%s,submitted_by_id,CURRENT_TIMESTAMP"
                + " FROM permits.permit_request WHERE id = '" + sent.id() + "'";
        try (var c = runtime.getConnection()) {
            c.setAutoCommit(false);
            act(c, marko);
            refused(c, insert.formatted("STAFF", "amount"));
            refused(c, insert.formatted("PORTAL", "1"));
            refused(c, "UPDATE permits.permit_request SET status = 'APPROVED', approved_at = CURRENT_TIMESTAMP WHERE id = '" + sent.id() + "'");
            refused(c, "INSERT INTO people.person_event(id,person_id,organization_id,actor_id,action,occurred_at) VALUES (gen_random_uuid(),'" + person + "','" + b + "','"
                    + marko.role() + "','SELF_REGISTERED',CURRENT_TIMESTAMP)");
            // In the name of another angler: neither their role nor their person.
            act(c, ana);
            refused(c, "INSERT INTO people.person_registration(id,person_id,organization_id,registered_by_id,registered_at) VALUES (gen_random_uuid(),'" + person + "','" + b + "','"
                    + ana.role() + "',CURRENT_TIMESTAMP)");
            assertThat(visible(c, sent.id())).isZero();
            c.rollback();
        }
        approve(sent.id(), true);
        passTerm(sent.id());
        String expire = "UPDATE permits.permit_request SET status = 'EXPIRED', expired_at = CURRENT_TIMESTAMP, version = version + 1 WHERE id = '" + sent.id() + "'";
        try (var c = runtime.getConnection()) {
            c.setAutoCommit(false);
            // The mode of the job has no effect in the name of a user, and staff do not expire requests.
            act(c, ana);
            worker(c);
            assertThat(visible(c, sent.id())).isZero();
            act(c, operator);
            refused(c, expire);
            c.rollback();
            worker(c);
            assertThat(visible(c, sent.id())).isEqualTo(1);
            refused(c, "UPDATE permits.permit_request SET status = 'CANCELLED', closed_at = CURRENT_TIMESTAMP, close_reason = 'x', closed_by_id = '"
                    + operator.role() + "' WHERE id = '" + sent.id() + "'");
            try (var q = c.createStatement(); var rows = q.executeQuery("SELECT count(*) FROM people.person")) {
                rows.next();
                assertThat(rows.getInt(1)).as("The job reads nobody's data").isZero();
            }
            try (var q = c.createStatement()) { assertThat(q.executeUpdate(expire)).isEqualTo(1); }
            c.rollback();
        }
        assertThat(version).isNotNull();
    }

    private Submit submit() { return new Submit(daily, TODAY.plusDays(3), null); }
    private void approve(UUID id, boolean verify) {
        var entered = requests.get(operator.staff(), operator.role(), id).request();
        if (verify) {
            var person = people.get(operator.staff(), operator.role(), entered.person().id()).person();
            people.verifyIdentity(operator.staff(), operator.role(), person.id(), new PersonRegistry.Verify(person.version(), VerificationMethod.ID_CARD, null));
        }
        requests.approve(operator.staff(), operator.role(), id, new PermitRequests.Confirm(entered.version()));
    }
    private void pay(UUID id, LocalDate collectedOn) {
        requests.pay(operator.staff(), operator.role(), id, UUID.randomUUID(), new RecordPayment(BANK_TRANSFER, "10", collectedOn, "I-" + id.toString().substring(0, 8), null));
    }
    private void expireAll() { for (int i = 0; i < 50 && expiry.expireNext(); i++) { } }
    /** The approval as it was three days ago, with a term that ended yesterday; the triggers refuse such a change. */
    private void passTerm(UUID id) throws SQLException {
        owner.setAutoCommit(false);
        try {
            for (String table : List.of("permits.permit_request", "billing.obligation")) execute("ALTER TABLE " + table + " DISABLE TRIGGER USER");
            execute("UPDATE permits.permit_request SET submitted_at = submitted_at - interval '3 days', approved_at = approved_at - interval '3 days',"
                    + " payment_due_at = CURRENT_TIMESTAMP - interval '1 minute' WHERE id = ?", id);
            execute("UPDATE billing.obligation SET created_at = created_at - interval '3 days', due_date = ? WHERE id = (SELECT obligation_id FROM permits.permit_request WHERE id = ?)",
                    TODAY.minusDays(1), id);
            for (String table : List.of("permits.permit_request", "billing.obligation")) execute("ALTER TABLE " + table + " ENABLE TRIGGER USER");
            owner.commit();
        } finally { owner.rollback(); owner.setAutoCommit(true); }
    }
    private void act(Connection c, Account account) throws SQLException {
        try (var q = c.prepareStatement("SELECT set_config('ribolov.issuer', ?, true), set_config('ribolov.subject', ?, true),"
                + " set_config('ribolov.operation_assignment_id', ?, true)")) {
            q.setString(1, ISSUER); q.setString(2, account.subject()); q.setString(3, account.role().toString()); q.execute();
        }
    }
    private void worker(Connection c) throws SQLException {
        try (var q = c.createStatement()) { q.execute("SELECT set_config('ribolov.permit_expiry_worker', 'true', true)"); }
    }
    private int visible(Connection c, UUID request) throws SQLException {
        try (var q = c.createStatement(); var rows = q.executeQuery("SELECT count(*) FROM permits.permit_request WHERE id = '" + request + "'")) {
            rows.next(); return rows.getInt(1);
        }
    }
    /** Refused by a policy or a trigger; the transaction goes on as before the statement. */
    private void refused(Connection c, String sql) throws SQLException {
        var savepoint = c.setSavepoint();
        try (var q = c.createStatement()) {
            assertThatThrownBy(() -> q.executeUpdate(sql)).as(sql).isInstanceOf(SQLException.class)
                    .satisfies(e -> assertThat(((SQLException) e).getSQLState()).as(sql).isIn("42501", "23514"));
        } finally { c.rollback(savepoint); }
    }
    private Account angler(String firstName, String lastName) {
        String subject = "angler-" + UUID.randomUUID();
        subjects.add(subject);
        var account = new Account(subject, null);
        registration.open(account.angler(), new SelfRegistration.Open(firstName, lastName, LocalDate.of(1990, 5, 17), "BA", null));
        return new Account(subject, contexts.available(ISSUER, subject).get(0).id());
    }
    private Account staff(UUID organization, String role) throws SQLException {
        String subject = "staff-" + UUID.randomUUID();
        UUID user = UUID.randomUUID(), assignment = UUID.randomUUID();
        subjects.add(subject);
        execute("INSERT INTO access.application_user(id,issuer,subject,display_name,active) VALUES (?,?,?,?,true)", user, ISSUER, subject, role);
        execute("INSERT INTO access.role_assignment(id,user_id,organization_id,role,valid_from) VALUES (?,?,?,?,CURRENT_TIMESTAMP - interval '10 days')",
                assignment, user, organization, role);
        return new Account(subject, assignment);
    }
    private UUID organization(String name) throws SQLException {
        UUID id = UUID.randomUUID(); organizations.add(id);
        execute("INSERT INTO organizations.organization(id,name,type,status) VALUES (?,?,'ASSOCIATION','ACTIVE')", id, name); return id;
    }
    private UUID area(UUID organization) throws SQLException {
        UUID id = UUID.randomUUID();
        execute("INSERT INTO waters.fishing_area(id,name) VALUES (?,?)", id, "IT portal " + id);
        execute("INSERT INTO waters.area_jurisdiction(id,area_id,organization_id,valid_from,valid_until,basis) VALUES (?,?,?,?,NULL,'Rješenje 1/2026')",
                UUID.randomUUID(), id, organization, Timestamp.from(TODAY.minusYears(1).atStartOfDay(ZONE).toInstant()));
        return id;
    }
    private UUID product(Account by, UUID covered) {
        var created = catalog.create(by.staff(), by.role(), new PermitCatalog.Draft(null, "Dnevna", Purpose.STANDARD, false, "10", null, Duration.DAY, null, TODAY, null, null, List.of(covered)));
        catalog.publish(by.staff(), by.role(), created.id(), new PermitCatalog.Confirm(created.versions().get(0).version()));
        return created.id();
    }
    private String status(UUID id) throws SQLException {
        try (var q = owner.createStatement(); var rows = q.executeQuery("SELECT status FROM permits.permit_request WHERE id = '" + id + "'")) { rows.next(); return rows.getString(1); }
    }
    private void execute(String sql, Object... values) throws SQLException {
        try (var q = owner.prepareStatement(sql)) { for (int i = 0; i < values.length; i++) q.setObject(i + 1, values[i]); q.execute(); }
    }
    private UUID single(String sql) throws SQLException {
        try (var q = owner.createStatement(); var rows = q.executeQuery(sql)) { rows.next(); return rows.getObject(1, UUID.class); }
    }
    private int count(String sql) throws SQLException {
        try (var q = owner.createStatement(); var rows = q.executeQuery(sql)) { rows.next(); return rows.getInt(1); }
    }
}
