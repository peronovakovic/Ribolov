package ba.ribolov.membership.internal;

import ba.ribolov.inbox.internal.AnglerInbox;
import ba.ribolov.journal.internal.CatchJournal;
import ba.ribolov.journal.internal.CatchRanking;
import ba.ribolov.inbox.internal.AnglerEmailDelivery;
import ba.ribolov.notifications.api.EmailDelivery;
import ba.ribolov.access.api.OperationalAccess;
import ba.ribolov.access.api.PortalAccounts;
import ba.ribolov.billing.internal.application.AnglerMemberships;
import ba.ribolov.billing.internal.application.FeeLedger;
import ba.ribolov.billing.model.Obligation;
import ba.ribolov.billing.model.Payment;
import ba.ribolov.membership.internal.application.AnglerMembershipRequests;
import ba.ribolov.access.api.Role;
import ba.ribolov.membership.internal.application.MembershipCatalog;
import ba.ribolov.membership.internal.application.MembershipCatalog.CategoryView;
import ba.ribolov.membership.internal.application.MembershipCatalog.CorrectFee;
import ba.ribolov.membership.internal.application.MembershipCatalog.CreateCategory;
import ba.ribolov.membership.internal.application.MembershipCatalog.FeeView;
import ba.ribolov.membership.internal.application.MembershipCatalog.Retire;
import ba.ribolov.membership.internal.application.MembershipCatalog.SetFee;
import ba.ribolov.membership.internal.application.MembershipRegistry;
import ba.ribolov.membership.internal.application.MembershipRegistry.ChangeStatus;
import ba.ribolov.membership.internal.application.MembershipRegistry.HistoryView;
import ba.ribolov.membership.internal.application.MembershipRegistry.Request;
import ba.ribolov.membership.internal.application.MembershipRegistry.View;
import ba.ribolov.people.internal.application.PersonRegistry;
import jakarta.persistence.EntityNotFoundException;
import jakarta.persistence.OptimisticLockException;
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
import org.springframework.security.authentication.TestingAuthenticationToken;
import org.springframework.security.authentication.event.InteractiveAuthenticationSuccessEvent;
import org.springframework.security.oauth2.core.oidc.OidcIdToken;
import org.springframework.security.oauth2.core.oidc.user.DefaultOidcUser;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import static org.mockito.Mockito.*;
import org.springframework.test.context.ActiveProfiles;
import static ba.ribolov.membership.model.MembershipStatus.*;
import static org.assertj.core.api.Assertions.*;

@SpringBootTest(properties = {
        "spring.datasource.url=${IT_DATABASE_URL}", "spring.datasource.username=${IT_DATABASE_USERNAME}",
        "spring.datasource.password=${IT_DATABASE_PASSWORD}", "spring.flyway.enabled=true",
        "spring.flyway.url=${IT_DATABASE_URL}", "spring.flyway.user=${IT_MIGRATION_USERNAME}",
        "spring.flyway.password=${IT_MIGRATION_PASSWORD}", "spring.jpa.hibernate.ddl-auto=validate",
        "ribolov.database.identity-context=true"
})
@ActiveProfiles("test")
class PostgresMembershipIT {
    private static final String ISSUER = "https://identity.example.test";
    private static final LocalDate SEASON = LocalDate.of(2026, 1, 1);
    private static final List<String> TABLES = List.of("membership.membership_category", "membership.membership_fee",
            "membership.membership", "membership.membership_event", "membership.association_member");
    private static final String INSERT_MEMBERSHIP = "INSERT INTO membership.membership(id,person_id,organization_id,category_id,fee_id,"
            + "start_date,end_date,status,requested_by_id,requested_at) VALUES (?,?,?,?,?,?::date,?::date,?,?,CURRENT_TIMESTAMP)";
    @Autowired MembershipCatalog catalog;
    @Autowired MembershipRegistry registry;
    @Autowired AnglerMembershipRequests anglerRequests;
    @Autowired AnglerMemberships portal;
    @Autowired FeeLedger ledger;
    @Autowired PersonRegistry people;
    @Autowired DataSource runtime;
    @Autowired AnglerInbox inbox;
    @Autowired CatchJournal journal;
    @Autowired CatchRanking ranking;
    @Autowired AnglerEmailDelivery delivery;
    @Autowired ApplicationEventPublisher events;
    @MockitoBean EmailDelivery mail;
    private Connection owner;
    private final List<UUID> users = new ArrayList<>(), organizations = new ArrayList<>();
    private UUID operatorA, adminA, operatorB, adminB, wardenA, sys, a, b;
    private UUID operatorARole, adminARole, operatorBRole, adminBRole, wardenARole, sysRole;

    @BeforeEach
    void fixtures() throws Exception {
        owner = DriverManager.getConnection(System.getenv("IT_DATABASE_URL"), System.getenv("IT_MIGRATION_USERNAME"), System.getenv("IT_MIGRATION_PASSWORD"));
        operatorA = user("Operater A"); adminA = user("Admin A"); operatorB = user("Operater B"); adminB = user("Admin B");
        wardenA = user("Čuvar A"); sys = user("System");
        a = organization("A", "ASSOCIATION"); b = organization("B", "ASSOCIATION");
        operatorARole = role(operatorA, a, "OPERATOR");
        adminARole = role(adminA, a, "ASSOCIATION_ADMIN");
        operatorBRole = role(operatorB, b, "OPERATOR");
        adminBRole = role(adminB, b, "ASSOCIATION_ADMIN");
        wardenARole = role(wardenA, a, "WARDEN");
        sysRole = role(sys, null, "SYSTEM_ADMIN");
    }
    @AfterEach
    void cleanup() throws Exception {
        if (owner == null) return;
        try {
            for (UUID organization : organizations) {
                // An approval opens the fee obligation, which refers to the membership.
                execute("DELETE FROM notifications.angler_email WHERE contact_id IN (SELECT c.id FROM notifications.angler_contact c"
                        + " JOIN people.person_account a ON a.id = c.account_id JOIN people.person_registration r ON r.person_id = a.person_id"
                        + " WHERE r.organization_id = ?)", organization);
                execute("DELETE FROM notifications.notification_read WHERE account_id IN (SELECT a.id FROM people.person_account a"
                        + " JOIN people.person_registration r ON r.person_id = a.person_id WHERE r.organization_id = ?)", organization);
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
                    execute("DELETE FROM journal.catch_entry WHERE account_id IN (SELECT id FROM people.person_account WHERE person_id = ?)", person);
                    execute("DELETE FROM people.person_account WHERE person_id = ?", person);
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

    private void login(UUID member, String email, boolean verified) {
        var token = OidcIdToken.withTokenValue("test").issuer(ISSUER).subject(member.toString())
                .claim("email", email).claim("email_verified", verified).build();
        var login = new TestingAuthenticationToken(new DefaultOidcUser(List.of(), token), null, "ROLE_USER");
        events.publishEvent(new InteractiveAuthenticationSuccessEvent(login, getClass()));
    }

    @Test
    void voluntaryRankingExposesOnlyApprovedMeasurementsWhileTheProfileIsActive() throws Exception {
        UUID member = user("Marko"), role = role(member, null, "ANGLER");
        UUID link = UUID.randomUUID();
        execute("INSERT INTO people.person_account(id,person_id,user_id,linked_at) VALUES (?,?,?,CURRENT_TIMESTAMP)",
                link, person(operatorA, operatorARole, "Marko", "Marić"), member);
        var author = new PortalAccounts.Caller(ISSUER, member.toString(), null, false, "Marko");
        var reader = new PortalAccounts.Caller(ISSUER, operatorA.toString(), null, false, "Operater");
        String species = "Šaran " + UUID.randomUUID();
        var entry = journal.save(author, role, null, new CatchJournal.Input(null, LocalDate.of(2024, 7, 3),
                species, "Skriveno", 44.72, 17.1, null, new java.math.BigDecimal("37.5"), false, "Privatno", List.of(), List.of()));
        var length = CatchRanking.Metric.LENGTH;
        assertThat(ranking.list(reader, length, species, null, 0).items()).isEmpty();
        journal.participate(author, role, entry.id(), new CatchJournal.Participation(0L, true));
        assertThat(ranking.list(reader, length, species.toLowerCase(Locale.ROOT), "2024-07", 0).items())
                .singleElement().satisfies(item -> {
                    assertThat(item.angler()).isEqualTo("Marko");
                    assertThat(item.own()).isFalse();
                    assertThat(item.lengthCm()).isEqualByComparingTo("37.5");
                    assertThat(item.month()).isEqualTo("2024-07");
                });
        assertThat(ranking.list(author, length, species, null, 0).items().getFirst().own()).isTrue();
        assertThat(ranking.list(reader, CatchRanking.Metric.WEIGHT, species, null, 0).items()).isEmpty();
        try (Connection c = runtime.getConnection(); var sql = c.createStatement()) {
            c.setAutoCommit(false);
            assertThat(count(c, "SELECT count(*) FROM journal.catch_ranking")).isZero();
            sql.execute("SELECT set_config('ribolov.issuer','" + ISSUER + "',true),"
                    + " set_config('ribolov.subject','" + operatorA + "',true), set_config('ribolov.site_reader','on',true)");
            try (var rows = sql.executeQuery("SELECT * FROM journal.catch_ranking WHERE species = '" + species + "'")) {
                assertThat(rows.next()).isTrue();
                assertThat(rows.getMetaData().getColumnCount()).isEqualTo(6);
            }
            assertThat(count(c, "SELECT count(*) FROM journal.catch_entry")).isZero();
            assertThat(count(c, "SELECT count(*) FROM journal.catch_photo")).isZero();
            assertThat(sql.executeUpdate("UPDATE journal.catch_entry SET ranked = false WHERE id = '" + entry.id() + "'")).isZero();
            c.rollback();
        }
        var edited = journal.save(author, role, entry.id(), new CatchJournal.Input(1L, entry.caughtOn(), species,
                "Izmjena", null, null, entry.weightKg(), entry.lengthCm(), false, null, List.of(), List.of()));
        assertThat(edited.ranked()).isFalse();
        assertThat(ranking.list(reader, length, species, null, 0).items()).isEmpty();
        journal.participate(author, role, entry.id(), new CatchJournal.Participation(edited.version(), true));
        execute("UPDATE people.person_account SET ended_at = CURRENT_TIMESTAMP WHERE id = ?", link);
        assertThat(ranking.list(reader, length, species, null, 0).items()).isEmpty();
    }

    @Test
    void journalAndPhotosArePrivateEvenForStaffAndEnforcedByRuntimePolicies() throws Exception {
        UUID member = user("Ribolovac"), role = role(member, null, "ANGLER");
        UUID person = person(operatorA, operatorARole, "Marko", "Marić");
        UUID link = UUID.randomUUID();
        execute("INSERT INTO people.person_account(id,person_id,user_id,linked_at) VALUES (?,?,?,CURRENT_TIMESTAMP)", link, person, member);
        UUID second = user("Drugi"), secondRole = role(second, null, "ANGLER");
        execute("INSERT INTO people.person_account(id,person_id,user_id,linked_at) VALUES (?,?,?,CURRENT_TIMESTAMP)",
                UUID.randomUUID(), person(operatorA, operatorARole, "Ivan", "Ivić"), second);
        var caller = new PortalAccounts.Caller(ISSUER, member.toString(), null, false, "Marko");
        var other = new PortalAccounts.Caller(ISSUER, second.toString(), null, false, "Ivan");
        var jpeg = new java.io.ByteArrayOutputStream();
        javax.imageio.ImageIO.write(new java.awt.image.BufferedImage(2, 2, 1), "jpeg", jpeg);
        var input = new CatchJournal.Input(null, LocalDate.of(2024, 4, 5), "Šaran", "Kod mosta", 44.2, 17.1,
                new java.math.BigDecimal("0.560"), null, true, null, List.of(), List.of(Base64.getEncoder().encodeToString(jpeg.toByteArray())));
        var entry = journal.save(caller, role, null, input);
        var photo = entry.photos().getFirst();
        var secondFish = journal.save(caller, role, null, new CatchJournal.Input(null, input.caughtOn(),
                "šaran", "Kod vrbe", null, null, null, null, true, null, List.of(), List.of()));
        var stats = journal.overview(caller, role, 2024, 0).stats();
        assertThat(stats.totalKg()).isEqualByComparingTo("0.56");
        assertThat(stats.count()).isEqualTo(2);
        assertThat(stats.speciesCount()).isOne();
        journal.delete(caller, role, secondFish.id(), secondFish.version());
        assertThat(journal.photo(caller, role, entry.id(), photo)).isNotEmpty();
        assertThat(journal.overview(other, secondRole, null, 0).items()).isEmpty();
        assertThatThrownBy(() -> journal.photo(other, secondRole, entry.id(), photo)).isInstanceOf(EntityNotFoundException.class);
        assertThatThrownBy(() -> journal.delete(other, secondRole, entry.id(), 0)).isInstanceOf(EntityNotFoundException.class);
        try (Connection c = runtime.getConnection(); var sql = c.createStatement()) {
            c.setAutoCommit(false);
            for (var actor : List.of(List.of(operatorA, operatorARole), List.of(second, secondRole))) {
                operational(c, actor.get(0), actor.get(1));
                assertThat(count(c, "SELECT count(*) FROM journal.catch_entry WHERE id = '" + entry.id() + "'")).isZero();
                assertThat(count(c, "SELECT count(*) FROM journal.catch_photo WHERE id = '" + photo + "'")).isZero();
                assertThat(sql.executeUpdate("DELETE FROM journal.catch_entry WHERE id = '" + entry.id() + "'")).isZero();
                assertSqlState("42501", () -> sql.executeUpdate("INSERT INTO journal.catch_photo VALUES (gen_random_uuid(), '"
                        + entry.id() + "', 2, 'x')"));
                c.rollback();
            }
            operational(c, member, role);
            assertSqlState("23514", () -> sql.executeUpdate("UPDATE journal.catch_entry SET weight_kg = -1 WHERE id = '" + entry.id() + "'"));
            c.rollback();
        }
        var edited = journal.save(caller, role, entry.id(), new CatchJournal.Input(entry.version(), input.caughtOn(),
                "Klen", "Kod vrbe", null, null, null, null, true, null, entry.photos(), List.of()));
        assertThat(edited.version()).isEqualTo(1);
        assertThat(edited.photos()).containsExactly(photo);
        journal.delete(caller, role, entry.id(), edited.version());
        assertThat(count(owner, "SELECT count(*) FROM journal.catch_photo WHERE id = '" + photo + "'")).isZero();
    }

    @Test
    void anglerSeesOwnSeasonsAndOnlyWithdrawsOwnPendingPortalRequests() throws Exception {
        var today = LocalDate.now(java.time.ZoneId.of("Europe/Sarajevo"));
        UUID member = user("Ribolovac"), assignment = role(member, null, "ANGLER");
        UUID person = person(operatorA, operatorARole, "Marko", "Marić");
        execute("INSERT INTO people.person_account(id,person_id,user_id,linked_at) VALUES (?,?,?,CURRENT_TIMESTAMP)", UUID.randomUUID(), person, member);
        var caller = new PortalAccounts.Caller(ISSUER, member.toString(), "marko@example.test", true, "Marko");
        login(member, "Marko@example.test", true);
        UUID category = pricedCategory(adminA, adminARole, "Portal");
        var quote = anglerRequests.preview(caller, assignment, new AnglerMembershipRequests.Selection(category, today.getYear()));
        var submit = new AnglerMembershipRequests.Submit(category, today.getYear(), quote.feeId(), quote.feeVersion(), null);
        var sent = anglerRequests.submit(caller, assignment, submit);
        var other = registry.request(caller(operatorA), operatorARole, new Request(
                person(operatorA, operatorARole, "Ivan", "Ivić"), category, SEASON, SEASON.plusYears(1), null));
        assertThat(portal.overview(caller, assignment).memberships()).singleElement().satisfies(item -> {
            assertThat(item.id()).isEqualTo(sent.id());
            assertThat(item.withdrawable()).isTrue();
        });
        assertThat(registry.get(caller(operatorA), operatorARole, sent.id()).requestedBy()).isEqualTo("Ribolovac");
        assertThatThrownBy(() -> registry.get(caller(operatorB), operatorBRole, sent.id())).isInstanceOf(EntityNotFoundException.class);
        try (var connection = runtime.getConnection()) {
            connection.setAutoCommit(false);
            operational(connection, member, assignment);
            assertThat(count(connection, "SELECT count(*) FROM membership.membership WHERE id = '" + other.membership().id() + "'")).isZero();
            try (var statement = connection.createStatement()) {
                assertSqlState("42501", () -> statement.executeUpdate("UPDATE membership.membership SET status='APPROVED' WHERE id='" + sent.id() + "'"));
            } finally { connection.rollback(); }
        }
        anglerRequests.withdraw(caller, assignment, sent.id(), new AnglerMembershipRequests.Withdraw(sent.version()));
        assertThat(registry.get(caller(operatorA), operatorARole, sent.id()).history()).hasSize(2);
        var second = anglerRequests.submit(caller, assignment, submit);
        registry.changeStatus(caller(operatorA), operatorARole, second.id(), new ChangeStatus(second.version(), APPROVED, null));
        var fee = ledger.list(caller(operatorA), operatorARole, null, null, second.id(), 0).items().get(0);
        assertThat(portal.overview(caller, assignment).memberships()).filteredOn(item -> item.id().equals(second.id()))
                .singleElement().satisfies(item -> {
                    assertThat(item.active()).isFalse();
                    assertThat(item.payment()).isEqualTo(Obligation.State.UNSETTLED);
                });
        ledger.record(caller(operatorA), operatorARole, fee.id(), UUID.randomUUID(),
                new FeeLedger.RecordPayment(Payment.Method.CASH, "100", today, "P-" + UUID.randomUUID().toString().substring(0, 8), null));
        assertThat(portal.overview(caller, assignment).memberships()).filteredOn(AnglerMemberships.Item::active)
                .singleElement().satisfies(item -> assertThat(item.paidOn()).isEqualTo(today));
        var notices = inbox.overview(caller, assignment).items();
        assertThat(notices).extracting(AnglerInbox.Item::kind).containsExactlyInAnyOrder(
                AnglerInbox.Kind.MEMBERSHIP_APPROVED, AnglerInbox.Kind.MEMBERSHIP_PAID);
        assertThat(inbox.read(caller, assignment, notices.stream().map(AnglerInbox.Item::id).toList()).unread()).isZero();
        assertThat(delivery.deliverNext()).isTrue();
        verify(mail).send(eq("marko@example.test"), eq("Ribolov – Članstvo je odobreno"), contains("Moja članstva"));
        login(member, "new@example.test", true);
        assertThat(delivery.deliverNext()).isTrue();
        verify(mail).send(eq("new@example.test"), eq("Ribolov – Evidentirana je uplata članarine"), contains("Moja članstva"));
        assertThat(delivery.deliverNext()).isFalse();
        login(member, "unknown@example.test", false);
        assertThat(count(owner, "SELECT count(*) FROM notifications.angler_contact WHERE email = 'new@example.test'")).isZero();
        UUID next = pricedCategory(adminB, adminBRole, "Novo");
        var preview = anglerRequests.preview(caller, assignment, new AnglerMembershipRequests.Selection(next, today.getYear() + 1));
        var nextRequest = anglerRequests.submit(caller, assignment, new AnglerMembershipRequests.Submit(
                next, today.getYear() + 1, preview.feeId(), preview.feeVersion(), null));
        assertThat(portal.overview(caller, assignment).memberships()).extracting(AnglerMemberships.Item::organizationId).containsExactly(b, a, a);
        var card = portal.card(caller, assignment, second.id());
        assertThat(card.status()).isEqualTo(AnglerMemberships.CardStatus.ACTIVE);
        assertThat(card.holder()).isEqualTo("Marko Marić");
        assertThat(card.memberNumber()).matches("[0-9]{8,}");
        var neighbor = registry.changeStatus(caller(operatorA), operatorARole, other.membership().id(),
                new ChangeStatus(other.membership().version(), APPROVED, null));
        assertThat(neighbor.memberNumber()).isNotEqualTo(card.memberNumber());
        assertThatThrownBy(() -> portal.card(caller, assignment, other.membership().id())).isInstanceOf(EntityNotFoundException.class);
        assertThatThrownBy(() -> portal.card(caller, assignment, sent.id())).isInstanceOf(EntityNotFoundException.class);
        var renewed = registry.request(caller(operatorA), operatorARole, new Request(
                person, category, today.withDayOfYear(1).plusYears(1), today.withDayOfYear(1).plusYears(2), null));
        registry.changeStatus(caller(operatorA), operatorARole, renewed.membership().id(),
                new ChangeStatus(renewed.membership().version(), APPROVED, null));
        assertThat(portal.card(caller, assignment, renewed.membership().id()).memberNumber()).isEqualTo(card.memberNumber());
        var elsewhere = registry.changeStatus(caller(operatorB), operatorBRole, nextRequest.id(),
                new ChangeStatus(nextRequest.version(), APPROVED, null));
        assertThat(elsewhere.memberNumber()).isNotNull().isNotEqualTo(card.memberNumber());
        assertThat(portal.card(caller, assignment, nextRequest.id()).memberNumber()).isEqualTo(elsewhere.memberNumber());
        try (var connection = runtime.getConnection()) {
            connection.setAutoCommit(false);
            operational(connection, member, assignment);
            assertThat(count(connection, "SELECT count(*) FROM membership.association_member")).isEqualTo(2);
            assertThat(count(connection, "SELECT count(*) FROM membership.association_member WHERE member_number = " + neighbor.memberNumber())).isZero();
            try (var q = connection.createStatement()) {
                // PostgreSQL rejects an explicit value for GENERATED ALWAYS before checking grants.
                assertSqlState("428C9", () -> q.executeUpdate("UPDATE membership.association_member SET member_number = 9999"));
            } finally { connection.rollback(); }
            operational(connection, member, assignment);
            try (var q = connection.createStatement()) {
                assertSqlState("42501", () -> q.executeUpdate("UPDATE membership.association_member SET member_number = DEFAULT"));
            } finally { connection.rollback(); }
            operational(connection, operatorB, operatorBRole);
            assertThat(count(connection, "SELECT count(*) FROM membership.association_member")).isEqualTo(1);
            try (var q = connection.createStatement()) {
                assertSqlState("42501", () -> q.executeUpdate("DELETE FROM membership.association_member"));
            } finally { connection.rollback(); }
        }
    }

    @Test
    void staffKeepMembershipsWithRuntimeAccountAndAssociationsAreIsolated() {
        assertThatThrownBy(() -> catalog.create(caller(operatorA), operatorARole, new CreateCategory("Redovni"))).isInstanceOf(AccessDeniedException.class);
        UUID category = catalog.create(caller(adminA), adminARole, new CreateCategory("Redovni")).id();
        assertThatThrownBy(() -> catalog.create(caller(adminA), adminARole, new CreateCategory("redovni"))).isInstanceOf(IllegalStateException.class);
        catalog.setFee(caller(adminA), adminARole, category, new SetFee(SEASON, "100"));
        var priced = catalog.setFee(caller(adminA), adminARole, category, new SetFee(SEASON.plusYears(1), "120.50"));
        assertThat(priced.fees()).extracting(FeeView::amount).containsExactly("100.00", "120.50");
        // An operator reads the price list and who among the staff entered it.
        assertThat(catalog.list(caller(operatorA), operatorARole)).filteredOn(view -> !view.regular()).singleElement().satisfies(view ->
                assertThat(view.fees()).extracting(FeeView::createdBy).containsOnly("Admin A"));
        var unused = priced.fees().get(1);
        var corrected = catalog.correctFee(caller(adminA), adminARole, category, unused.id(), new CorrectFee(unused.version(), "125", "Pogrešan unos"));
        assertThat(corrected.fees()).extracting(FeeView::amount).containsExactly("100.00", "125.00");

        UUID person = person(operatorA, operatorARole, "Marko", "Šarić");
        var requested = registry.request(caller(operatorA), operatorARole, new Request(person, category, SEASON, SEASON.plusYears(1), "Zahtjev na šalteru"));
        UUID id = requested.membership().id();
        assertThat(requested.membership().fee()).isEqualTo("100.00");
        assertThat(requested.requestedBy()).isEqualTo("Operater A");
        var first = corrected.fees().get(0);
        assertThatThrownBy(() -> catalog.correctFee(caller(adminA), adminARole, category, first.id(), new CorrectFee(first.version(), "90", "Naknadna izmjena")))
                .isInstanceOf(IllegalStateException.class);

        assertThatThrownBy(() -> registry.changeStatus(caller(operatorA), operatorARole, id, new ChangeStatus(-1L, APPROVED, null))).isInstanceOf(OptimisticLockException.class);
        var approved = registry.changeStatus(caller(operatorA), operatorARole, id, new ChangeStatus(requested.membership().version(), APPROVED, null));
        assertThatThrownBy(() -> registry.changeStatus(caller(operatorA), operatorARole, id,
                new ChangeStatus(approved.membership().version(), SUSPENDED, "Odluka uprave"))).isInstanceOf(AccessDeniedException.class);
        var suspended = registry.changeStatus(caller(adminA), adminARole, id, new ChangeStatus(approved.membership().version(), SUSPENDED, "Odluka uprave"));
        assertThat(suspended.membership().status()).isEqualTo(SUSPENDED);
        assertThat(suspended.history()).extracting(HistoryView::newStatus).containsExactly(REQUESTED, APPROVED, SUSPENDED);
        assertThat(suspended.history()).extracting(HistoryView::actor).containsExactly("Operater A", "Operater A", "Admin A");
        assertThat(suspended.history().get(2).actorRole()).isEqualTo(Role.ASSOCIATION_ADMIN);
        assertThat(registry.list(caller(operatorA), operatorARole, "saric", SUSPENDED, person, 0).items()).extracting(View::id).containsExactly(id);
        assertThat(registry.get(caller(operatorA), operatorARole, id).history()).hasSize(3);

        // Another association sees neither the price list nor the membership, and cannot touch them.
        assertThat(catalog.list(caller(adminB), adminBRole)).filteredOn(view -> !view.regular()).isEmpty();
        assertThat(registry.list(caller(adminB), adminBRole, "", null, null, 0).items()).isEmpty();
        assertThatThrownBy(() -> registry.get(caller(adminB), adminBRole, id)).isInstanceOf(EntityNotFoundException.class);
        assertThatThrownBy(() -> registry.changeStatus(caller(adminB), adminBRole, id,
                new ChangeStatus(suspended.membership().version(), TERMINATED, "Tuđe članstvo"))).isInstanceOf(EntityNotFoundException.class);
        assertThatThrownBy(() -> catalog.setFee(caller(adminB), adminBRole, category, new SetFee(SEASON.plusYears(2), "1"))).isInstanceOf(EntityNotFoundException.class);
        assertThatThrownBy(() -> registry.request(caller(operatorB), operatorBRole, new Request(person, category, SEASON, SEASON.plusYears(1), null)))
                .isInstanceOf(EntityNotFoundException.class);
        assertThatThrownBy(() -> registry.list(caller(sys), sysRole, "", null, null, 0)).isInstanceOf(AccessDeniedException.class);
        assertThatThrownBy(() -> catalog.list(caller(wardenA), wardenARole)).isInstanceOf(AccessDeniedException.class);

        var retired = catalog.retire(caller(adminA), adminARole, category, new Retire(corrected.version()));
        assertThat(retired.retiredAt()).isNotNull();
        assertThatThrownBy(() -> registry.request(caller(operatorA), operatorARole, new Request(person, category, SEASON.plusYears(1), SEASON.plusYears(2), null)))
                .isInstanceOf(IllegalStateException.class);
        assertThat(catalog.create(caller(adminA), adminARole, new CreateCategory("Redovni")).id()).isNotEqualTo(category);
    }

    @Test
    void onlyOneOfTwoConcurrentApprovalsOfOverlappingRequestsSucceeds() throws Exception {
        UUID category = pricedCategory(adminA, adminARole, "Redovni");
        UUID person = person(operatorA, operatorARole, "Marko", "Šarić");
        var one = registry.request(caller(operatorA), operatorARole, new Request(person, category, SEASON, SEASON.plusYears(1), null)).membership();
        var two = registry.request(caller(adminA), adminARole, new Request(person, category, SEASON.plusMonths(6), SEASON.plusMonths(18), null)).membership();
        var start = new CountDownLatch(1);
        try (var pool = Executors.newFixedThreadPool(2)) {
            var first = pool.submit(approval(start, operatorA, operatorARole, one));
            var second = pool.submit(approval(start, adminA, adminARole, two));
            start.countDown();
            assertThat(List.of(first.get(30, TimeUnit.SECONDS), second.get(30, TimeUnit.SECONDS))).containsExactlyInAnyOrder(true, false);
        }
        assertThat(count(owner, "SELECT count(*) FROM membership.membership WHERE person_id = '" + person + "' AND status = 'APPROVED'")).isEqualTo(1);
        assertThat(count(owner, "SELECT count(*) FROM membership.membership WHERE person_id = '" + person + "' AND status = 'REQUESTED'")).isEqualTo(1);
        assertThat(count(owner, "SELECT count(*) FROM membership.membership_event WHERE organization_id = '" + a + "' AND new_status = 'APPROVED'")).isEqualTo(1);

        // The same person may be a member of another association in the same period.
        execute("INSERT INTO people.person_registration(id,person_id,organization_id,registered_by_id,registered_at) VALUES (?,?,?,?,CURRENT_TIMESTAMP)",
                UUID.randomUUID(), person, b, operatorBRole);
        UUID categoryB = pricedCategory(adminB, adminBRole, "Redovni");
        var elsewhere = registry.request(caller(operatorB), operatorBRole, new Request(person, categoryB, SEASON, SEASON.plusYears(1), null)).membership();
        assertThat(registry.changeStatus(caller(operatorB), operatorBRole, elsewhere.id(), new ChangeStatus(elsewhere.version(), APPROVED, null))
                .membership().status()).isEqualTo(APPROVED);
    }

    @Test
    void everyAssociationHasTheRegularCategoryForGood() throws Exception {
        // Made with the association, first in the list, without a price until the administrator sets one.
        var regular = catalog.list(caller(adminA), adminARole).get(0);
        assertThat(regular.name()).isEqualTo("Redovni član");
        assertThat(regular.regular()).isTrue();
        assertThat(regular.fees()).isEmpty();
        assertThat(catalog.setFee(caller(adminA), adminARole, regular.id(), new SetFee(SEASON, "50")).fees()).hasSize(1);
        assertThatThrownBy(() -> catalog.create(caller(adminA), adminARole, new CreateCategory("redovni član"))).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> catalog.retire(caller(adminA), adminARole, regular.id(), new Retire(regular.version())))
                .isInstanceOf(IllegalStateException.class);
        // Other categories stay the association's choice.
        assertThat(catalog.create(caller(adminA), adminARole, new CreateCategory("Penzioner")).regular()).isFalse();
        try (Connection c = runtime.getConnection()) {
            c.setAutoCommit(false);
            operational(c, adminA, adminARole);
            // The application neither makes a category regular nor retires the regular one.
            try (var q = c.prepareStatement("INSERT INTO membership.membership_category(id,organization_id,name,regular) VALUES (?,?,'Drugi redovni',true)")) {
                q.setObject(1, UUID.randomUUID()); q.setObject(2, a); assertSqlState("42501", q::executeUpdate);
            }
            c.rollback();
            operational(c, adminA, adminARole);
            try (var q = c.prepareStatement("UPDATE membership.membership_category SET retired_at = now() WHERE id = ?")) {
                q.setObject(1, regular.id()); assertSqlState("23514", q::executeUpdate);
            }
            c.rollback();
            operational(c, adminA, adminARole);
            try (var q = c.prepareStatement("UPDATE membership.membership_category SET regular = false WHERE id = ?")) {
                q.setObject(1, regular.id()); assertSqlState("42501", q::executeUpdate);
            }
            c.rollback();
        }
        // A ministry or a federation has no categories.
        UUID federation = organization("Savez", "FEDERATION");
        assertThat(count(owner, "SELECT count(*) FROM membership.membership_category WHERE organization_id = '" + federation + "'")).isZero();
    }

    @Test
    void rowPoliciesIsolateMembershipsAndProtectHistory() throws Exception {
        UUID category = pricedCategory(adminA, adminARole, "Redovni");
        UUID fee = catalog.list(caller(adminA), adminARole).stream().filter(view -> view.id().equals(category)).findFirst().orElseThrow().fees().get(0).id();
        UUID spare = catalog.create(caller(adminA), adminARole, new CreateCategory("Počasni")).id();
        UUID spareFee = catalog.setFee(caller(adminA), adminARole, spare, new SetFee(SEASON, "10")).fees().get(0).id();
        UUID mine = person(operatorA, operatorARole, "Marko", "Šarić");
        UUID membership = registry.request(caller(operatorA), operatorARole, new Request(mine, category, SEASON, SEASON.plusYears(1), null)).membership().id();
        UUID categoryB = pricedCategory(adminB, adminBRole, "Redovni");
        UUID foreignPerson = person(operatorB, operatorBRole, "Petar", "Ilić");
        UUID foreign = registry.request(caller(operatorB), operatorBRole, new Request(foreignPerson, categoryB, SEASON, SEASON.plusYears(1), null)).membership().id();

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

            // Staff see the records of their own association only; the history is part of the record for operators too.
            operational(connection, operatorA, operatorARole);
            assertThat(count(connection, "SELECT count(*) FROM membership.membership_category")).isEqualTo(3); // With "Redovni član" of each association.
            assertThat(count(connection, "SELECT count(*) FROM membership.membership_fee")).isEqualTo(2);
            assertThat(count(connection, "SELECT count(*) FROM membership.membership")).isEqualTo(1);
            assertThat(count(connection, "SELECT count(*) FROM membership.membership WHERE id = '" + foreign + "'")).isZero();
            assertThat(count(connection, "SELECT count(*) FROM membership.membership_event")).isEqualTo(5);
            assertThat(count(connection, "SELECT count(*) FROM membership.membership_event WHERE organization_id = '" + b + "'")).isZero();
            connection.rollback();

            String request = "INSERT INTO membership.membership(id,person_id,organization_id,category_id,fee_id,start_date,end_date,status,requested_by_id,requested_at)"
                    + " VALUES ('" + UUID.randomUUID() + "','%s','" + a + "','" + category + "','" + fee + "','2028-01-01','2029-01-01','%s','%s',CURRENT_TIMESTAMP)";
            // An operator cannot change the price list, skip the request, write in another name, rewrite or delete anything.
            for (String forbidden : List.of(
                    "INSERT INTO membership.membership_category(id,organization_id,name) VALUES ('" + UUID.randomUUID() + "','" + a + "','Porodični')",
                    "INSERT INTO membership.membership_fee(id,category_id,valid_from,amount,created_by_id,created_at) VALUES ('" + UUID.randomUUID() + "','" + category + "','2027-01-01',120,'" + adminARole + "',CURRENT_TIMESTAMP)",
                    request.formatted(mine, "APPROVED", operatorARole),
                    request.formatted(mine, "REQUESTED", adminARole),
                    "INSERT INTO membership.membership_event(id,occurred_at,actor_id,organization_id,membership_id,action) VALUES ('" + UUID.randomUUID() + "',CURRENT_TIMESTAMP,'" + adminARole + "','" + a + "','" + membership + "','MEMBERSHIP_STATUS_CHANGED')",
                    "DELETE FROM membership.membership_category", "DELETE FROM membership.membership_fee", "DELETE FROM membership.membership",
                    "DELETE FROM membership.membership_event", "UPDATE membership.membership SET start_date = '2020-01-01'",
                    "UPDATE membership.membership SET fee_id = '" + spareFee + "'", "UPDATE membership.membership_event SET reason = 'Izmijenjeno'",
                    "UPDATE membership.membership_category SET name = 'Izmijenjeno'", "UPDATE membership.membership_fee SET valid_from = '2020-01-01'")) {
                operational(connection, operatorA, operatorARole);
                try (var q = connection.createStatement()) { assertSqlState("42501", () -> q.executeUpdate(forbidden)); }
                connection.rollback();
            }
            operational(connection, operatorA, operatorARole);
            try (var q = connection.createStatement()) {
                assertSqlState("23514", () -> q.executeUpdate(request.formatted(foreignPerson, "REQUESTED", operatorARole)));
            }
            connection.rollback();
            // What an operator may not change is simply not there to be changed.
            operational(connection, operatorA, operatorARole);
            try (var q = connection.createStatement()) {
                assertThat(q.executeUpdate("UPDATE membership.membership_category SET retired_at = CURRENT_TIMESTAMP")).isZero();
                assertThat(q.executeUpdate("UPDATE membership.membership_fee SET amount = 1")).isZero();
                assertThat(q.executeUpdate("UPDATE membership.membership SET status = 'APPROVED' WHERE id = '" + foreign + "'")).isZero();
                assertThat(q.executeUpdate(request.formatted(mine, "REQUESTED", operatorARole))).isEqualTo(1);
                // The operator decides on a request, but does not change an approved membership.
                assertThat(q.executeUpdate("UPDATE membership.membership SET status = 'APPROVED' WHERE id = '" + membership + "'")).isEqualTo(1);
                assertSqlState("42501", () -> q.executeUpdate("UPDATE membership.membership SET status = 'SUSPENDED' WHERE id = '" + membership + "'"));
            }
            connection.rollback();
            operational(connection, operatorA, operatorARole);
            try (var q = connection.createStatement()) {
                assertSqlState("42501", () -> q.executeUpdate("UPDATE membership.membership SET status = 'SUSPENDED' WHERE id = '" + membership + "'"));
            }
            connection.rollback();

            // The administrator follows the same order of statuses and cannot reopen what is closed or retired.
            operational(connection, adminA, adminARole);
            try (var q = connection.createStatement()) {
                assertThat(q.executeUpdate("UPDATE membership.membership SET status = 'APPROVED' WHERE id = '" + membership + "'")).isEqualTo(1);
                assertThat(q.executeUpdate("UPDATE membership.membership SET status = 'SUSPENDED' WHERE id = '" + membership + "'")).isEqualTo(1);
                assertThat(q.executeUpdate("UPDATE membership.membership SET status = 'TERMINATED' WHERE id = '" + membership + "'")).isEqualTo(1);
                assertSqlState("42501", () -> q.executeUpdate("UPDATE membership.membership SET status = 'APPROVED' WHERE id = '" + membership + "'"));
            }
            connection.rollback();
            operational(connection, adminA, adminARole);
            try (var q = connection.createStatement()) {
                assertThat(q.executeUpdate("UPDATE membership.membership_fee SET amount = 11 WHERE id = '" + spareFee + "'")).isEqualTo(1);
                assertThat(q.executeUpdate("UPDATE membership.membership_category SET retired_at = CURRENT_TIMESTAMP WHERE id = '" + spare + "'")).isEqualTo(1);
                assertSqlState("42501", () -> q.executeUpdate("UPDATE membership.membership_category SET retired_at = NULL WHERE id = '" + spare + "'"));
            }
            connection.rollback();
            operational(connection, adminA, adminARole);
            try (var q = connection.createStatement()) {
                // The amount a membership was requested under is final, even for the administrator.
                assertSqlState("23514", () -> q.executeUpdate("UPDATE membership.membership_fee SET amount = 1 WHERE id = '" + fee + "'"));
            }
            connection.rollback();
            operational(connection, adminA, adminARole);
            try (var q = connection.createStatement()) {
                assertThat(q.executeUpdate("UPDATE membership.membership_fee SET amount = 1 WHERE category_id = '" + categoryB + "'")).isZero();
                assertSqlState("42501", () -> q.executeUpdate("INSERT INTO membership.membership_category(id,organization_id,name) VALUES ('" + UUID.randomUUID() + "','" + b + "','Tuđa')"));
            }
            connection.rollback();
        }
        assertThat(count(owner, "SELECT count(*) FROM membership.membership WHERE id = '" + membership + "' AND status = 'REQUESTED' AND version = 0")).isEqualTo(1);
    }

    @Test
    void databaseRejectsInvalidMembershipRows() throws Exception {
        UUID category = catalog.create(caller(adminA), adminARole, new CreateCategory("Redovni")).id();
        catalog.setFee(caller(adminA), adminARole, category, new SetFee(SEASON, "100"));
        List<FeeView> fees = catalog.setFee(caller(adminA), adminARole, category, new SetFee(SEASON.plusYears(1), "120")).fees();
        UUID fee = fees.get(0).id(), nextFee = fees.get(1).id();
        UUID categoryB = pricedCategory(adminB, adminBRole, "Redovni");
        UUID feeB = catalog.list(caller(adminB), adminBRole).stream().filter(view -> view.id().equals(categoryB)).findFirst().orElseThrow().fees().get(0).id();
        UUID person = person(operatorA, operatorARole, "Marko", "Šarić");
        UUID foreignPerson = person(operatorB, operatorBRole, "Petar", "Ilić");
        UUID federation = organization("Savez", "FEDERATION");

        assertSqlState("23514", () -> execute("INSERT INTO membership.membership_category(id,organization_id,name) VALUES (?,?,'Redovni')", UUID.randomUUID(), federation));
        assertSqlState("23514", () -> execute("INSERT INTO membership.membership_category(id,organization_id,name) VALUES (?,?,' ')", UUID.randomUUID(), a));
        assertSqlState("23505", () -> execute("INSERT INTO membership.membership_category(id,organization_id,name) VALUES (?,?,'REDOVNI')", UUID.randomUUID(), a));
        String price = "INSERT INTO membership.membership_fee(id,category_id,valid_from,amount,created_by_id,created_at) VALUES (?,?,?::date,?,?,CURRENT_TIMESTAMP)";
        assertSqlState("23514", () -> execute(price, UUID.randomUUID(), category, "2028-01-01", 0, adminARole));
        assertSqlState("23514", () -> execute(price, UUID.randomUUID(), category, "2028-01-01", 100, operatorARole));
        assertSqlState("23514", () -> execute(price, UUID.randomUUID(), category, "2028-01-01", 100, adminBRole));
        assertSqlState("23505", () -> execute(price, UUID.randomUUID(), category, "2026-01-01", 90, adminARole));

        UUID approved = UUID.randomUUID();
        execute(INSERT_MEMBERSHIP, approved, person, a, category, fee, "2026-01-01", "2027-01-01", "APPROVED", operatorARole);
        // Approved and suspended periods exclude each other; a request for the same days does not.
        assertSqlState("23P01", () -> execute(INSERT_MEMBERSHIP, UUID.randomUUID(), person, a, category, fee, "2026-06-01", "2026-12-01", "SUSPENDED", operatorARole));
        execute(INSERT_MEMBERSHIP, UUID.randomUUID(), person, a, category, fee, "2026-06-01", "2026-12-01", "REQUESTED", operatorARole);
        execute(INSERT_MEMBERSHIP, UUID.randomUUID(), person, a, category, nextFee, "2027-01-01", "2028-01-01", "APPROVED", operatorARole);
        // A JMBG has 13 digits and an identity card number carries no surrounding spaces.
        execute("UPDATE membership.membership SET national_id = '1705990100028', identity_card_number = 'AB 123456' WHERE id = ?", approved);
        assertSqlState("23514", () -> execute("UPDATE membership.membership SET national_id = '170599010002' WHERE id = ?", approved));
        assertSqlState("23514", () -> execute("UPDATE membership.membership SET national_id = '17059901000A8' WHERE id = ?", approved));
        assertSqlState("23514", () -> execute("UPDATE membership.membership SET identity_card_number = ' AB1' WHERE id = ?", approved));
        assertSqlState("23514", () -> execute(INSERT_MEMBERSHIP, UUID.randomUUID(), person, a, category, fee, "2029-01-01", "2029-01-01", "REQUESTED", operatorARole));
        assertSqlState("23514", () -> execute(INSERT_MEMBERSHIP, UUID.randomUUID(), person, a, category, nextFee, "2029-01-01", "2030-01-01", "ACTIVE", operatorARole));
        // The price list version must be the one in force on the first day of the period, when there is one.
        assertSqlState("23514", () -> execute(INSERT_MEMBERSHIP, UUID.randomUUID(), person, a, category, nextFee, "2026-06-01", "2026-07-01", "REQUESTED", operatorARole));
        assertSqlState("23514", () -> execute(INSERT_MEMBERSHIP, UUID.randomUUID(), person, a, category, fee, "2029-01-01", "2030-01-01", "REQUESTED", operatorARole));
        assertSqlState("23514", () -> execute(INSERT_MEMBERSHIP, UUID.randomUUID(), person, a, category, fee, "2025-01-01", "2026-01-01", "REQUESTED", operatorARole));
        // Without a price on its first day, a period takes the first price introduced during it, and no other.
        execute(INSERT_MEMBERSHIP, UUID.randomUUID(), person, a, category, fee, "2025-06-01", "2026-06-01", "REQUESTED", operatorARole);
        assertSqlState("23514", () -> execute(INSERT_MEMBERSHIP, UUID.randomUUID(), person, a, category, nextFee, "2025-06-01", "2027-06-01", "REQUESTED", operatorARole));
        // Everything in a membership belongs to one association, which keeps the person.
        assertSqlState("23514", () -> execute(INSERT_MEMBERSHIP, UUID.randomUUID(), person, a, categoryB, feeB, "2029-01-01", "2030-01-01", "REQUESTED", operatorARole));
        assertSqlState("23514", () -> execute(INSERT_MEMBERSHIP, UUID.randomUUID(), person, a, category, feeB, "2029-01-01", "2030-01-01", "REQUESTED", operatorARole));
        assertSqlState("23514", () -> execute(INSERT_MEMBERSHIP, UUID.randomUUID(), foreignPerson, a, category, nextFee, "2029-01-01", "2030-01-01", "REQUESTED", operatorARole));
        assertSqlState("23514", () -> execute(INSERT_MEMBERSHIP, UUID.randomUUID(), person, a, category, nextFee, "2029-01-01", "2030-01-01", "REQUESTED", wardenARole));
        assertSqlState("23514", () -> execute(INSERT_MEMBERSHIP, UUID.randomUUID(), person, a, category, nextFee, "2029-01-01", "2030-01-01", "REQUESTED", operatorBRole));

        String event = "INSERT INTO membership.membership_event(id,occurred_at,actor_id,organization_id,membership_id,category_id,action) VALUES (?,CURRENT_TIMESTAMP,?,?,?,?,'FEE_SET')";
        assertSqlState("23514", () -> execute(event, UUID.randomUUID(), adminARole, a, null, null));
        assertSqlState("23514", () -> execute(event, UUID.randomUUID(), adminARole, a, approved, category));
        assertSqlState("23514", () -> execute(event, UUID.randomUUID(), adminBRole, b, approved, null));
        assertSqlState("23514", () -> execute(event, UUID.randomUUID(), adminBRole, b, null, category));
        assertSqlState("23514", () -> execute("UPDATE membership.membership_fee SET amount = 1 WHERE id = ?", fee));
        assertSqlState("23503", () -> execute("DELETE FROM membership.membership_category WHERE id = ?", category));
        assertSqlState("23503", () -> execute("DELETE FROM membership.membership_fee WHERE id = ?", fee));
    }

    private Callable<Boolean> approval(CountDownLatch start, UUID user, UUID assignment, View membership) {
        return () -> {
            start.await();
            try {
                registry.changeStatus(caller(user), assignment, membership.id(), new ChangeStatus(membership.version(), APPROVED, null));
                return true;
            } catch (IllegalStateException overlapping) { return false; }
        };
    }
    private UUID pricedCategory(UUID admin, UUID assignment, String name) {
        CategoryView category = catalog.create(caller(admin), assignment, new CreateCategory(name));
        catalog.setFee(caller(admin), assignment, category.id(), new SetFee(SEASON, "100"));
        return category.id();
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
