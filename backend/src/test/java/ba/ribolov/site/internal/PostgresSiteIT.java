package ba.ribolov.site.internal;

import ba.ribolov.access.api.OperationalAccess;
import ba.ribolov.access.api.PortalAccounts;
import ba.ribolov.inbox.internal.AnglerInbox;
import ba.ribolov.rules.internal.application.FishingBanRegister;
import ba.ribolov.access.internal.administration.AdminCaller;
import ba.ribolov.access.internal.territory.TerritoryService;
import ba.ribolov.waters.api.AreaManagement.Guide;
import ba.ribolov.waters.model.AreaGuide.Kind;
import java.time.Instant;
import jakarta.persistence.EntityNotFoundException;
import java.sql.*;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.*;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import javax.sql.DataSource;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.oauth2.core.oidc.OidcIdToken;
import org.springframework.security.oauth2.core.oidc.user.DefaultOidcUser;
import org.springframework.test.context.ActiveProfiles;
import static org.assertj.core.api.Assertions.*;

/** The web site of associations through the runtime account and its row policies. */
@SpringBootTest(properties = {
        "spring.datasource.url=${IT_DATABASE_URL}", "spring.datasource.username=${IT_DATABASE_USERNAME}",
        "spring.datasource.password=${IT_DATABASE_PASSWORD}", "spring.flyway.enabled=true",
        "spring.flyway.url=${IT_DATABASE_URL}", "spring.flyway.user=${IT_MIGRATION_USERNAME}",
        "spring.flyway.password=${IT_MIGRATION_PASSWORD}", "spring.jpa.hibernate.ddl-auto=validate",
        "ribolov.database.identity-context=true"
})
@ActiveProfiles("test")
class PostgresSiteIT {
    private static final String ISSUER = "https://identity.example.test";
    private static final LocalDate TODAY = LocalDate.now(ZoneId.of("Europe/Sarajevo"));
    @Autowired AssociationSite site;
    @Autowired PublicWaters waters;
    @Autowired FavoriteWaters favorites;
    @Autowired AnglerInbox inbox;
    @Autowired FishingBanRegister bans;
    @Autowired FavoriteWatersController favoritesController;
    @Autowired FishingCalendar calendar;
    @Autowired TerritoryService territory;
    @Autowired DataSource runtime;
    private Connection owner;
    private final List<UUID> users = new ArrayList<>(), organizations = new ArrayList<>(), areas = new ArrayList<>();
    private UUID reader, inactive, adminA, adminB, a, b, archived, river, lake, oldArea, product, retired, draft, category, retiredCategory;
    private String tag;

    @BeforeEach
    void fixtures() throws Exception {
        owner = DriverManager.getConnection(System.getenv("IT_DATABASE_URL"), System.getenv("IT_MIGRATION_USERNAME"), System.getenv("IT_MIGRATION_PASSWORD"));
        tag = UUID.randomUUID().toString().substring(0, 8);
        reader = user("Stranac", true); inactive = user("Ugašen", false);
        UUID adminUserA = user("Admin A", true), adminUserB = user("Admin B", true);
        a = organization("Site A " + tag, "ACTIVE"); b = organization("Site B " + tag, "ACTIVE"); archived = organization("Site C " + tag, "ARCHIVED");
        execute("UPDATE organizations.organization SET contact_email = 'a@example.test' WHERE id = ?", a);
        adminA = role(adminUserA, a, "ASSOCIATION_ADMIN"); adminB = role(adminUserB, b, "ASSOCIATION_ADMIN");
        // The river is managed now, the lake from tomorrow; the old area no longer.
        river = area("Rijeka " + tag); lake = area("Jezero " + tag); oldArea = area("Bivše " + tag);
        jurisdiction(river, a, "CURRENT_TIMESTAMP - interval '30 days'", null);
        jurisdiction(lake, a, "CURRENT_TIMESTAMP + interval '1 day'", null);
        jurisdiction(oldArea, a, "CURRENT_TIMESTAMP - interval '30 days'", "CURRENT_TIMESTAMP - interval '1 day'");
        execute("INSERT INTO rules.fishing_ban(id,area_id,organization_id,starts_at,ends_at,reason,created_by_id,created_at)"
                + " VALUES (?,?,?,CURRENT_TIMESTAMP,NULL,'Mrijest',?,CURRENT_TIMESTAMP)", UUID.randomUUID(), river, a, adminA);
        // A ban is never backdated; this one is lifted as soon as it is published, so it has ended.
        UUID lifted = UUID.randomUUID();
        execute("INSERT INTO rules.fishing_ban(id,area_id,organization_id,starts_at,ends_at,reason,created_by_id,created_at)"
                + " VALUES (?,?,?,CURRENT_TIMESTAMP,NULL,'Ukinuta',?,CURRENT_TIMESTAMP)", lifted, river, a, adminA);
        execute("UPDATE rules.fishing_ban SET lifted_at = CURRENT_TIMESTAMP, lifted_by_id = ?, lift_reason = 'Greška' WHERE id = ?", adminA, lifted);
        product = product(a, adminA, "Dnevna " + tag, "15.00", true);
        retired = product(a, adminA, "Povučena " + tag, "20.00", true);
        execute("UPDATE permits.permit_product SET retired_at = CURRENT_TIMESTAMP, retired_by_id = ? WHERE id = ?", adminA, retired);
        draft = product(a, adminA, "Nacrt " + tag, "30.00", false);
        category = category(a, adminA, "Redovni " + tag, "50.00");
        retiredCategory = category(a, adminA, "Stari " + tag, "40.00");
        execute("UPDATE membership.membership_category SET retired_at = CURRENT_TIMESTAMP WHERE id = ?", retiredCategory);
    }

    @AfterEach
    void cleanup() throws Exception {
        if (owner == null) return;
        try {
            for (UUID id : organizations) {
                execute("DELETE FROM access.administration_event WHERE jurisdiction_id IN (SELECT id FROM waters.area_jurisdiction WHERE organization_id = ?)", id);
                execute("DELETE FROM waters.area_event WHERE jurisdiction_id IN (SELECT id FROM waters.area_jurisdiction WHERE organization_id = ?)", id);
                execute("DELETE FROM waters.area_guide WHERE jurisdiction_id IN (SELECT id FROM waters.area_jurisdiction WHERE organization_id = ?)", id);
                execute("DELETE FROM permits.product_version_area WHERE version_id IN (SELECT v.id FROM permits.product_version v"
                        + " JOIN permits.permit_product p ON p.id = v.product_id WHERE p.organization_id = ?)", id);
                execute("DELETE FROM permits.product_version WHERE product_id IN (SELECT id FROM permits.permit_product WHERE organization_id = ?)", id);
                execute("DELETE FROM permits.permit_product WHERE organization_id = ?", id);
                execute("DELETE FROM rules.fishing_ban WHERE organization_id = ?", id);
                execute("DELETE FROM membership.membership_fee WHERE category_id IN (SELECT id FROM membership.membership_category WHERE organization_id = ?)", id);
                execute("DELETE FROM membership.membership_category WHERE organization_id = ?", id);
                execute("DELETE FROM waters.area_jurisdiction WHERE organization_id = ?", id);
            }
            for (UUID id : areas) execute("DELETE FROM waters.fishing_area WHERE id = ?", id);
            for (UUID id : users) execute("DELETE FROM access.role_assignment WHERE user_id = ?", id);
            for (UUID id : organizations) execute("DELETE FROM organizations.organization WHERE id = ?", id);
            for (UUID id : users) execute("DELETE FROM access.application_user WHERE id = ?", id);
        } finally { owner.close(); users.clear(); organizations.clear(); areas.clear(); }
    }

    @Test
    void calendarCombinesEffectiveBansWithNoticesScopedToTheirJurisdiction() throws Exception {
        var manager = new AdminCaller(ISSUER, subjectOf(adminA).toString(), Instant.now());
        var other = new AdminCaller(ISSUER, subjectOf(adminB).toString(), Instant.now());
        var period = territory.jurisdictions(manager, adminA, river).getFirst().id();
        var day = TODAY.plusDays(3);
        var month = java.time.YearMonth.from(day).toString();
        var notice = new ba.ribolov.waters.api.AreaManagement.Notice(ba.ribolov.waters.model.AreaEvent.Kind.COMPETITION,
                "Kup " + tag, day, day, java.time.LocalTime.of(8, 30), "Okupljanje na obali");
        assertThatThrownBy(() -> territory.publishEvent(other, adminB, period, notice, "Tuđe područje"))
                .isInstanceOf(EntityNotFoundException.class);
        var event = territory.publishEvent(manager, adminA, period, notice, "Objava");
        assertThat(territory.schedule(manager, adminA, period).items()).containsExactly(event);
        var rows = calendar.calendar(caller(reader), month).items().stream().filter(e -> e.areaId().equals(river)).toList();
        assertThat(rows).extracting(FishingCalendar.Entry::kind).containsExactly("BAN", "COMPETITION");
        assertThat(rows.getFirst().lastDay()).isNull();
        assertThat(rows.getFirst().details()).isEqualTo("Mrijest");
        assertThat(rows.getLast().startsAt()).isEqualTo(day.atTime(8, 30).atZone(AssociationSite.BUSINESS_ZONE).toInstant());
        try (var c = runtime.getConnection(); var sql = c.createStatement()) {
            c.setAutoCommit(false);
            String filter = " WHERE id = '" + event.id() + "'";
            assertThat(count(c, "SELECT count(*) FROM waters.area_event" + filter)).isZero();
            identity(c, null, true);
            assertThat(count(c, "SELECT count(*) FROM waters.area_event" + filter)).isOne();
            assertThat(sql.executeUpdate("UPDATE waters.area_event SET withdrawn = true" + filter)).isZero();
            c.rollback();
        }
        assertThatThrownBy(() -> territory.withdrawEvent(manager, adminA, period, event.id(), 2L, "Greška"))
                .isInstanceOf(jakarta.persistence.OptimisticLockException.class);
        territory.withdrawEvent(manager, adminA, period, event.id(), event.version(), "Odgođeno");
        assertThat(calendar.calendar(caller(reader), month).items()).extracting(FishingCalendar.Entry::id).doesNotContain(event.id());
    }

    @Test
    void favoritesArePrivateToTheActiveAccountLinkAndRequireAPublicGuide() throws Exception {
        var role = role(reader, null, "ANGLER");
        var manager = new AdminCaller(ISSUER, subjectOf(adminA).toString(), Instant.now());
        var jurisdiction = territory.jurisdictions(manager, adminA, river).getFirst().id();
        var person = UUID.randomUUID();
        var account = UUID.randomUUID();
        execute("INSERT INTO people.person(id,first_name,last_name,normalized_name,birth_date,identity_status)"
                + " VALUES (?,'Marko','Test','marko test','1990-01-01','UNVERIFIED')", person);
        try {
            execute("INSERT INTO people.person_account(id,person_id,user_id,linked_at) VALUES (?,?,?,CURRENT_TIMESTAMP - interval '1 hour')",
                    account, person, reader);
            var live = territory.saveGuide(manager, adminA, jurisdiction, new Guide(null, "Vrbas", Kind.RIVER,
                    null, null, null, "Pravila", true), "Objava");
            var token = OidcIdToken.withTokenValue("test").issuer(ISSUER).subject(reader.toString()).build();
            var login = new DefaultOidcUser(List.of(), token);
            try (var pool = Executors.newFixedThreadPool(2)) {
                var first = pool.submit(() -> favoritesController.add(login, role, river));
                var second = pool.submit(() -> favoritesController.add(login, role, river));
                assertThat(first.get(15, TimeUnit.SECONDS).getStatusCode().value()).isEqualTo(204);
                assertThat(second.get(15, TimeUnit.SECONDS).getStatusCode().value()).isEqualTo(204);
            }
            assertThat(favorites.list(caller(reader), role)).containsExactly(river);
            try (var c = runtime.getConnection(); var sql = c.createStatement()) {
                c.setAutoCommit(false);
                identity(c, null, true);
                assertThat(count(c, "SELECT count(*) FROM site.favorite_water")).isZero();
                assertThat(sql.executeUpdate("DELETE FROM site.favorite_water WHERE account_id = '" + account + "'")).isZero();
                identity(c, role, false);
                assertThat(count(c, "SELECT count(*) FROM site.favorite_water")).isOne();
                assertThatThrownBy(() -> sql.executeUpdate("INSERT INTO site.favorite_water(id,account_id,area_id,saved_at)"
                        + " VALUES (gen_random_uuid(),'" + account + "','" + lake + "',CURRENT_TIMESTAMP)"))
                        .isInstanceOf(SQLException.class).extracting("SQLState").isEqualTo("42501");
                c.rollback();
            }
            var hidden = territory.saveGuide(manager, adminA, jurisdiction, new Guide(live.version(), "Vrbas", Kind.RIVER,
                    null, null, null, "Pravila", false), "Povlačenje");
            favorites.remove(caller(reader), role, river);
            assertThat(favorites.list(caller(reader), role)).isEmpty();
            territory.saveGuide(manager, adminA, jurisdiction, new Guide(hidden.version(), "Vrbas", Kind.RIVER,
                    null, null, null, "Pravila", true), "Objava");
            favorites.add(caller(reader), role, waters.location(river));
            execute("UPDATE people.person_account SET ended_at = CURRENT_TIMESTAMP WHERE id = ?", account);
            assertThatThrownBy(() -> favorites.list(caller(reader), role)).isInstanceOf(AccessDeniedException.class);
        } finally {
            execute("DELETE FROM site.favorite_water WHERE account_id = ?", account);
            execute("DELETE FROM people.person_account WHERE id = ?", account);
            execute("DELETE FROM people.person WHERE id = ?", person);
        }
    }

    @Test
    void onlyChangesSinceFollowingAreVisibleAndReceiptsRequireTheSpecificChange() throws Exception {
        var role = role(reader, null, "ANGLER");
        var angler = caller(reader);
        var admin = new OperationalAccess.Caller(ISSUER, subjectOf(adminA).toString());
        var manager = new AdminCaller(ISSUER, admin.subject(), Instant.now());
        var jurisdiction = territory.jurisdictions(manager, adminA, river).getFirst().id();
        var person = UUID.randomUUID();
        var account = UUID.randomUUID();
        execute("INSERT INTO people.person(id,first_name,last_name,normalized_name,birth_date,identity_status)"
                + " VALUES (?,'Ana','Test','ana test','1990-01-01','UNVERIFIED')", person);
        try {
            execute("INSERT INTO people.person_account(id,person_id,user_id,linked_at) VALUES (?,?,?,CURRENT_TIMESTAMP - interval '1 hour')",
                    account, person, reader);
            var live = territory.saveGuide(manager, adminA, jurisdiction, new Guide(null, "Vrbas", Kind.RIVER,
                    null, null, null, "Pravila", true), "Objava");
            var old = bans.publish(admin, adminA, new FishingBanRegister.Publish(river, null, null, "Stara zabrana"));
            favorites.add(angler, role, waters.location(river));
            assertThat(inbox.overview(angler, role).items()).isEmpty();
            var change = bans.publish(admin, adminA, new FishingBanRegister.Publish(river, null, null, "Mrijest"));
            var first = inbox.overview(angler, role);
            assertThat(first.items()).singleElement().satisfies(item -> {
                assertThat(item.kind()).isEqualTo(AnglerInbox.Kind.BAN_PUBLISHED);
                assertThat(item.subject()).isEqualTo("Vrbas");
                assertThat(item.targetId()).isEqualTo(river);
                assertThat(item.occurredAt()).isEqualTo(change.createdAt());
            });
            try (var c = runtime.getConnection(); var sql = c.createStatement()) {
                c.setAutoCommit(false);
                identity(c, null, true);
                assertThat(count(c, "SELECT count(*) FROM notifications.favorite_ban_event")).isZero();
                identity(c, role, false);
                assertThat(count(c, "SELECT count(*) FROM notifications.favorite_ban_event")).isOne();
                assertThatExceptionOfType(SQLException.class).isThrownBy(() -> sql.executeUpdate(
                        "INSERT INTO notifications.notification_read(id,account_id,kind,ban_id,read_at)"
                        + " VALUES (gen_random_uuid(),'" + account + "','BAN_LIFTED','" + change.id() + "',CURRENT_TIMESTAMP)"))
                        .satisfies(error -> assertThat(error.getSQLState()).isEqualTo("42501"));
                c.rollback();
            }
            var ids = List.of(first.items().getFirst().id());
            assertThat(inbox.read(angler, role, ids).unread()).isZero();
            bans.lift(admin, adminA, change.id(), new FishingBanRegister.Lift(change.version(), "Interna bilješka"));
            bans.lift(admin, adminA, old.id(), new FishingBanRegister.Lift(old.version(), "Ukinuto"));
            var after = inbox.overview(angler, role);
            assertThat(after.unread()).isEqualTo(2);
            assertThat(after.items()).extracting(AnglerInbox.Item::kind)
                    .containsExactly(AnglerInbox.Kind.BAN_LIFTED, AnglerInbox.Kind.BAN_LIFTED, AnglerInbox.Kind.BAN_PUBLISHED);
            assertThat(inbox.read(angler, role, after.items().stream().map(AnglerInbox.Item::id).toList()).unread()).isZero();
            assertThat(inbox.overview(angler, role).unread()).isZero();
            favorites.remove(angler, role, river);
            assertThat(inbox.overview(angler, role).items()).isEmpty();
            favorites.add(angler, role, waters.location(river));
            assertThat(inbox.overview(angler, role).items()).isEmpty();
            bans.publish(admin, adminA, new FishingBanRegister.Publish(river, TODAY.plusDays(2), null, "Najava"));
            assertThat(inbox.overview(angler, role).unread()).isOne();
            territory.saveGuide(manager, adminA, jurisdiction, new Guide(live.version(), "Vrbas", Kind.RIVER,
                    null, null, null, "Pravila", false), "Povlačenje");
            assertThat(inbox.overview(angler, role).items()).isEmpty();
        } finally {
            execute("DELETE FROM notifications.notification_read WHERE account_id = ?", account);
            execute("DELETE FROM site.favorite_water WHERE account_id = ?", account);
            execute("DELETE FROM people.person_account WHERE id = ?", account);
            execute("DELETE FROM people.person WHERE id = ?", person);
        }
    }

    @Test
    void onlyCurrentPublishedGuidesAreVisibleWithoutAnIdentity() throws Exception {
        var manager = new AdminCaller(ISSUER, subjectOf(adminA).toString(), Instant.now());
        var other = new AdminCaller(ISSUER, subjectOf(adminB).toString(), Instant.now());
        UUID period;
        try (var q = owner.prepareStatement("SELECT id FROM waters.area_jurisdiction WHERE area_id = ?")) {
            q.setObject(1, river);
            try (var rows = q.executeQuery()) { rows.next(); period = rows.getObject(1, UUID.class); }
        }
        var draft = new Guide(null, "Trebišnjica " + tag, Kind.RIVER, 44.1, 17.2, "Kod mosta", "Samo s obale", false);
        assertThatThrownBy(() -> territory.saveGuide(other, adminB, period, draft, "Test")).isInstanceOf(EntityNotFoundException.class);
        var saved = territory.saveGuide(manager, adminA, period, draft, "Priprema");
        assertThat(territory.guide(manager, adminA, period)).isEqualTo(saved);
        assertThat(waters.search(tag, null, 0).items()).isEmpty();
        assertThatThrownBy(() -> waters.details(river)).isInstanceOf(EntityNotFoundException.class);
        assertThatThrownBy(() -> waters.location(river)).isInstanceOf(EntityNotFoundException.class);
        var live = territory.saveGuide(manager, adminA, period, new Guide(saved.version(), saved.title(), Kind.RIVER,
                44.1, 17.2, saved.directions(), saved.rules(), true), "Objava");
        assertThat(waters.search("trebisnjica " + tag, Kind.RIVER, 0).items()).singleElement().satisfies(item -> {
            assertThat(item.id()).isEqualTo(river);
            assertThat(item.longitude()).isEqualTo(17.2);
        });
        assertThat(waters.search("Site A " + tag, null, 0).items()).hasSize(1);
        assertThat(waters.search(tag, Kind.LAKE, 0).items()).isEmpty();
        assertThat(waters.search("%" + tag, null, 0).items()).isEmpty();
        assertThatThrownBy(() -> waters.details(lake)).isInstanceOf(EntityNotFoundException.class);
        var detail = waters.details(river);
        assertThat(waters.location(river)).isEqualTo(detail.water());
        assertThat(detail.rules()).isEqualTo("Samo s obale");
        assertThat(detail.contactEmail()).isEqualTo("a@example.test");
        assertThat(detail.permits()).singleElement().satisfies(o -> assertThat(o.price()).isEqualTo("15.00"));
        assertThat(detail.bans()).singleElement().satisfies(b -> assertThat(b.reason()).isEqualTo("Mrijest"));
        try (var c = runtime.getConnection()) {
            c.setAutoCommit(false);
            assertThat(count(c, "SELECT count(*) FROM waters.area_guide")).isZero();
            try (var stmt = c.createStatement()) {
                stmt.execute("SELECT set_config('ribolov.public_waters','on',true)");
                assertThat(count(c, "SELECT count(*) FROM access.application_user")).isZero();
                assertThat(count(c, "SELECT count(*) FROM access.role_assignment")).isZero();
                assertThat(count(c, "SELECT count(*) FROM waters.fishing_area WHERE name LIKE '%" + tag + "'")).isOne();
                assertThat(stmt.executeUpdate("UPDATE waters.area_guide SET published = false")).isZero();
            } finally { c.rollback(); }
        }
        territory.saveGuide(manager, adminA, period, new Guide(live.version(), live.title(), Kind.RIVER,
                null, null, null, live.rules(), false), "Povlačenje");
        assertThatThrownBy(() -> waters.details(river)).isInstanceOf(EntityNotFoundException.class);
        assertThatThrownBy(() -> waters.location(river)).isInstanceOf(EntityNotFoundException.class);
    }

    @Test
    void anySignedInUserReadsThePublicSiteOfAnActiveAssociation() throws Exception {
        assertThat(site.associations(caller(reader), tag)).extracting(AssociationSite.Association::name)
                .containsExactly("Site A " + tag, "Site B " + tag);
        // A user who signed in but has no local account yet sees the site as well.
        assertThat(site.associations(caller(UUID.randomUUID()), tag)).hasSize(2);
        // The search ignores case and the diacritics of the local letters.
        UUID accented = organization("Trebišnjica Đurđevac " + tag, "ACTIVE");
        assertThat(site.associations(caller(reader), "TREBISNJICA DJURDJEVAC " + tag)).extracting(AssociationSite.Association::id).containsExactly(accented);
        assertThat(site.associations(caller(reader), "šnjica " + "đ")).extracting(AssociationSite.Association::id).contains(accented);
        assertThat(AssociationSite.fold("Čačak Žepče Ćuprija")).isEqualTo("cacak zepce cuprija");

        var shown = site.site(caller(reader), a);
        assertThat(shown.name()).isEqualTo("Site A " + tag);
        assertThat(shown.contactEmail()).isEqualTo("a@example.test");
        assertThat(shown.day()).isEqualTo(TODAY);
        assertThat(shown.areas()).extracting(AssociationSite.Area::name).containsExactly("Jezero " + tag, "Rijeka " + tag);
        assertThat(shown.areas().get(0).managedFrom()).isNotNull();
        assertThat(shown.areas().get(1).managedFrom()).isNull();
        assertThat(shown.areas().get(1).bans()).singleElement().satisfies(ban -> {
            assertThat(ban.reason()).isEqualTo("Mrijest");
            assertThat(ban.until()).isNull();
        });
        assertThat(shown.permits()).singleElement().satisfies(offer -> {
            assertThat(offer.name()).isEqualTo("Dnevna " + tag);
            assertThat(offer.price()).isEqualTo("15.00");
            assertThat(offer.duration()).isEqualTo("DAY");
            assertThat(offer.areas()).extracting(ba.ribolov.permits.api.PermitOffers.Area::name).containsExactly("Rijeka " + tag);
        });
        assertThat(shown.membership()).singleElement().satisfies(price -> {
            assertThat(price.name()).isEqualTo("Redovni " + tag);
            assertThat(price.amount()).isEqualTo("50.00");
        });

        assertThatThrownBy(() -> site.site(caller(reader), archived)).isInstanceOf(EntityNotFoundException.class);
        // A deactivated account sees no association at all.
        assertThat(site.associations(caller(inactive), tag)).isEmpty();
        assertThatThrownBy(() -> site.site(caller(inactive), a)).isInstanceOf(EntityNotFoundException.class);
        assertThatThrownBy(() -> site.site(new PortalAccounts.Caller(ISSUER, " ", null, false, null), a)).isInstanceOf(AccessDeniedException.class);
    }

    @Test
    void rowPoliciesShowTheSiteOnlyInItsModeAndNeverAllowWriting() throws Exception {
        try (var connection = runtime.getConnection()) {
            connection.setAutoCommit(false);
            // The administrator of another association, in their own role, sees nothing of association A as before.
            identity(connection, adminB, false);
            assertThat(visible(connection)).containsOnly(0);
            connection.rollback();
            // The site mode does not combine with a selected role.
            identity(connection, adminB, true);
            assertThat(visible(connection)).containsOnly(0);
            connection.rollback();
            // Without a role, the site shows only what is public: categories and products in use (a draft product too, but not
            // its unpublished version), the areas managed now or later and the bans that have not ended.
            identity(connection, null, true);
            assertThat(visible(connection)).containsExactly(2, 1, 2, 2, 1, 1); // "Redovni član" too, which the site leaves out while it has no price.
            assertThat(count(connection, "SELECT count(*) FROM organizations.organization WHERE id = '" + archived + "'")).isZero();
            assertThat(count(connection, "SELECT count(*) FROM access.role_assignment")).isZero();
            assertThat(count(connection, "SELECT count(*) FROM people.person")).isZero();
            assertThat(count(connection, "SELECT count(*) FROM membership.membership")).isZero();
            assertThat(count(connection, "SELECT count(*) FROM permits.permit")).isZero();
            assertThat(count(connection, "SELECT count(*) FROM billing.obligation")).isZero();
            try (var q = connection.prepareStatement("UPDATE membership.membership_fee SET amount = 1 WHERE category_id = ?")) {
                q.setObject(1, category); assertThat(q.executeUpdate()).isZero();
            }
            connection.rollback();
            identity(connection, null, true);
            try (var q = connection.prepareStatement("INSERT INTO membership.membership_category(id, organization_id, name) VALUES (?, ?, 'Upad')")) {
                q.setObject(1, UUID.randomUUID()); q.setObject(2, a);
                assertThatThrownBy(q::executeUpdate).isInstanceOf(SQLException.class)
                        .satisfies(e -> assertThat(((SQLException) e).getSQLState()).isEqualTo("42501"));
            }
            connection.rollback();
            // A deactivated account sees nothing even in the site mode.
            identity(connection, null, true, inactive);
            assertThat(visible(connection)).containsOnly(0);
            connection.rollback();
        }
    }

    /** Categories, fees, products, published versions with their areas (counted per area), current areas and open bans of A. */
    private List<Integer> visible(Connection connection) throws SQLException {
        return List.of(
                count(connection, "SELECT count(*) FROM membership.membership_category WHERE organization_id = '" + a + "'"),
                count(connection, "SELECT count(*) FROM membership.membership_fee f JOIN membership.membership_category c ON c.id = f.category_id"
                        + " WHERE c.organization_id = '" + a + "'"),
                count(connection, "SELECT count(*) FROM permits.permit_product WHERE organization_id = '" + a + "'"),
                count(connection, "SELECT count(*) FROM waters.fishing_area WHERE name LIKE '%" + tag + "'"),
                count(connection, "SELECT count(*) FROM permits.product_version v JOIN permits.product_version_area va ON va.version_id = v.id"
                        + " WHERE v.product_id = '" + product + "'"),
                count(connection, "SELECT count(*) FROM rules.fishing_ban WHERE organization_id = '" + a + "'"));
    }

    private void identity(Connection c, UUID context, boolean site) throws SQLException { identity(c, context, site, reader); }
    private void identity(Connection c, UUID context, boolean site, UUID user) throws SQLException {
        try (var q = c.prepareStatement("SELECT set_config('ribolov.issuer', ?, true), set_config('ribolov.subject', ?, true),"
                + " set_config('ribolov.operation_assignment_id', ?, true), set_config('ribolov.site_reader', ?, true)")) {
            q.setString(1, ISSUER); q.setString(2, (context == null ? user : subjectOf(context)).toString());
            q.setString(3, context == null ? "" : context.toString()); q.setString(4, site ? "on" : ""); q.execute();
        }
    }
    private UUID subjectOf(UUID assignment) throws SQLException {
        try (var q = owner.prepareStatement("SELECT user_id FROM access.role_assignment WHERE id = ?")) {
            q.setObject(1, assignment);
            try (var rows = q.executeQuery()) { rows.next(); return rows.getObject(1, UUID.class); }
        }
    }
    private PortalAccounts.Caller caller(UUID user) { return new PortalAccounts.Caller(ISSUER, user.toString(), null, false, null); }
    private UUID user(String name, boolean active) throws SQLException {
        UUID id = UUID.randomUUID(); users.add(id);
        execute("INSERT INTO access.application_user(id,issuer,subject,display_name,active) VALUES (?,?,?,?,?)", id, ISSUER, id.toString(), name, active);
        return id;
    }
    private UUID organization(String name, String status) throws SQLException {
        UUID id = UUID.randomUUID(); organizations.add(id);
        execute("INSERT INTO organizations.organization(id,name,type,status) VALUES (?,?,'ASSOCIATION',?)", id, name, status); return id;
    }
    private UUID role(UUID user, UUID organization, String role) throws SQLException {
        UUID id = UUID.randomUUID();
        execute("INSERT INTO access.role_assignment(id,user_id,organization_id,role,valid_from) VALUES (?,?,?,?,CURRENT_TIMESTAMP - interval '60 days')",
                id, user, organization, role);
        return id;
    }
    private UUID area(String name) throws SQLException {
        UUID id = UUID.randomUUID(); areas.add(id);
        execute("INSERT INTO waters.fishing_area(id,name) VALUES (?,?)", id, name); return id;
    }
    private void jurisdiction(UUID area, UUID organization, String from, String until) throws SQLException {
        execute("INSERT INTO waters.area_jurisdiction(id,area_id,organization_id,valid_from,valid_until,basis) VALUES (?,?,?,"
                + from + "," + (until == null ? "NULL" : until) + ",'Ugovor')", UUID.randomUUID(), area, organization);
    }
    private UUID product(UUID organization, UUID administrator, String name, String price, boolean published) throws SQLException {
        UUID id = UUID.randomUUID(), version = UUID.randomUUID();
        execute("INSERT INTO permits.permit_product(id,organization_id,created_by_id,created_at) VALUES (?,?,?,CURRENT_TIMESTAMP)", id, organization, administrator);
        execute("INSERT INTO permits.product_version(id,product_id,name,purpose,membership_required,price,duration,valid_from,created_by_id,created_at)"
                + " VALUES (?,?,?,'STANDARD',false,?::numeric,'DAY',?,?,CURRENT_TIMESTAMP)", version, id, name, price, TODAY, administrator);
        execute("INSERT INTO permits.product_version_area(version_id,area_id) VALUES (?,?)", version, river);
        if (published) execute("UPDATE permits.product_version SET published_at = CURRENT_TIMESTAMP, published_by_id = ? WHERE id = ?", administrator, version);
        return id;
    }
    private UUID category(UUID organization, UUID administrator, String name, String amount) throws SQLException {
        UUID id = UUID.randomUUID();
        execute("INSERT INTO membership.membership_category(id,organization_id,name) VALUES (?,?,?)", id, organization, name);
        execute("INSERT INTO membership.membership_fee(id,category_id,valid_from,amount,created_by_id,created_at) VALUES (?,?,?,?::numeric,?,CURRENT_TIMESTAMP)",
                UUID.randomUUID(), id, TODAY.minusDays(30), amount, administrator);
        return id;
    }
    private void execute(String sql, Object... values) throws SQLException {
        try (var q = owner.prepareStatement(sql)) { for (int i = 0; i < values.length; i++) q.setObject(i + 1, values[i]); q.executeUpdate(); }
    }
    private int count(Connection c, String sql) throws SQLException {
        try (var q = c.createStatement(); var rows = q.executeQuery(sql)) { rows.next(); return rows.getInt(1); }
    }
}
