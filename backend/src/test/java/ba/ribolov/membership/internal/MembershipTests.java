package ba.ribolov.membership.internal;

import ba.ribolov.access.api.OperationalAccess;
import ba.ribolov.access.api.Role;
import ba.ribolov.access.model.ApplicationUser;
import ba.ribolov.access.model.RoleAssignment;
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
import ba.ribolov.membership.internal.application.MembershipRegistry.Validity;
import ba.ribolov.membership.internal.application.MembershipRegistry.View;
import ba.ribolov.membership.internal.domain.MembershipEvent;
import ba.ribolov.membership.model.Membership;
import ba.ribolov.membership.model.MembershipCategory;
import ba.ribolov.membership.model.MembershipFee;
import ba.ribolov.organizations.model.Organization;
import ba.ribolov.organizations.model.OrganizationType;
import ba.ribolov.people.model.Person;
import ba.ribolov.people.model.PersonRegistration;
import jakarta.persistence.EntityManager;
import jakarta.persistence.EntityNotFoundException;
import jakarta.persistence.OptimisticLockException;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import org.springframework.transaction.annotation.Transactional;
import static ba.ribolov.membership.model.MembershipStatus.*;
import static org.assertj.core.api.Assertions.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest
@ActiveProfiles("test")
@AutoConfigureMockMvc
@Transactional
class MembershipTests {
    private static final String ISSUER = "https://identity.example.test";
    private static final LocalDate TODAY = LocalDate.now(ZoneId.of("Europe/Sarajevo"));
    private static final LocalDate SEASON = LocalDate.of(2026, 1, 1);
    @Autowired EntityManager em;
    @Autowired MembershipCatalog catalog;
    @Autowired MembershipRegistry registry;
    @Autowired MockMvc mvc;

    @Test
    void administratorKeepsCategoriesAndThePriceList() {
        var a = organization("Udruženje A");
        var b = organization("Udruženje B");
        var admin = context(Role.ASSOCIATION_ADMIN, a, "admin-a");
        var operator = context(Role.OPERATOR, a, "operator-a");
        var adminB = context(Role.ASSOCIATION_ADMIN, b, "admin-b");

        var created = catalog.create(caller("admin-a"), admin.getId(), new CreateCategory("  Redovni   članovi "));
        UUID id = created.id();
        assertThat(created.name()).isEqualTo("Redovni članovi");
        assertThat(created.fees()).isEmpty();
        assertThat(created.retiredAt()).isNull();
        assertThatThrownBy(() -> catalog.create(caller("admin-a"), admin.getId(), new CreateCategory("REDOVNI ČLANOVI"))).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> catalog.create(caller("admin-a"), admin.getId(), new CreateCategory(" "))).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> catalog.create(caller("operator-a"), operator.getId(), new CreateCategory("Počasni"))).isInstanceOf(AccessDeniedException.class);

        // A price change is a new version from a date; the earlier version ends where the next begins.
        catalog.setFee(caller("admin-a"), admin.getId(), id, new SetFee(SEASON, "100"));
        var priced = catalog.setFee(caller("admin-a"), admin.getId(), id, new SetFee(SEASON.plusYears(1), "120.5"));
        assertThat(priced.fees()).extracting(FeeView::amount).containsExactly("100.00", "120.50");
        assertThat(priced.fees()).extracting(FeeView::validUntil).containsExactly(SEASON.plusYears(1), null);
        assertThat(priced.fees()).allSatisfy(fee -> {
            assertThat(fee.used()).isFalse();
            assertThat(fee.createdBy()).isEqualTo("admin-a");
        });
        for (String invalid : new String[] {"12,5", "0", "0.00", "-5", "1.234", "", "abc", "123456789", null})
            assertThatThrownBy(() -> catalog.setFee(caller("admin-a"), admin.getId(), id, new SetFee(SEASON.plusYears(2), invalid)))
                    .as(String.valueOf(invalid)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> catalog.setFee(caller("admin-a"), admin.getId(), id, new SetFee(SEASON, "90"))).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> catalog.setFee(caller("admin-a"), admin.getId(), id, new SetFee(null, "90"))).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> catalog.setFee(caller("operator-a"), operator.getId(), id, new SetFee(SEASON.plusYears(2), "90"))).isInstanceOf(AccessDeniedException.class);

        // Operators read the price list; another association neither sees nor changes it.
        assertThat(catalog.list(caller("operator-a"), operator.getId())).extracting(CategoryView::id).containsExactly(id);
        assertThat(catalog.list(caller("admin-b"), adminB.getId())).isEmpty();
        var latest = priced.fees().get(1);
        assertThatThrownBy(() -> catalog.setFee(caller("admin-b"), adminB.getId(), id, new SetFee(SEASON.plusYears(2), "90"))).isInstanceOf(EntityNotFoundException.class);
        assertThatThrownBy(() -> catalog.retire(caller("admin-b"), adminB.getId(), id, new Retire(priced.version()))).isInstanceOf(EntityNotFoundException.class);
        assertThatThrownBy(() -> catalog.correctFee(caller("admin-b"), adminB.getId(), id, latest.id(), new CorrectFee(latest.version(), "90", "Tuđa cijena")))
                .isInstanceOf(EntityNotFoundException.class);

        // A typing mistake is corrected with a reason, while nobody has requested a membership under the price.
        assertThatThrownBy(() -> catalog.correctFee(caller("admin-a"), admin.getId(), id, latest.id(), new CorrectFee(latest.version(), "125", " ")))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> catalog.correctFee(caller("admin-a"), admin.getId(), id, latest.id(), new CorrectFee(-1L, "125", "Pogrešan unos")))
                .isInstanceOf(OptimisticLockException.class);
        assertThatThrownBy(() -> catalog.correctFee(caller("admin-a"), admin.getId(), id, latest.id(), new CorrectFee(latest.version(), "120.50", "Pogrešan unos")))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> catalog.correctFee(caller("operator-a"), operator.getId(), id, latest.id(), new CorrectFee(latest.version(), "125", "Pogrešan unos")))
                .isInstanceOf(AccessDeniedException.class);
        var other = catalog.create(caller("admin-a"), admin.getId(), new CreateCategory("Počasni"));
        assertThatThrownBy(() -> catalog.correctFee(caller("admin-a"), admin.getId(), other.id(), latest.id(), new CorrectFee(latest.version(), "125", "Pogrešan unos")))
                .isInstanceOf(EntityNotFoundException.class);
        var corrected = catalog.correctFee(caller("admin-a"), admin.getId(), id, latest.id(), new CorrectFee(latest.version(), "125", "Pogrešan unos"));
        assertThat(corrected.fees()).extracting(FeeView::amount).containsExactly("100.00", "125.00");
        var fixed = corrected.fees().get(1);
        assertThat(fixed.version()).isGreaterThan(latest.version());

        var person = person(operator, "Marko", "Šarić");
        registry.request(caller("operator-a"), operator.getId(), new Request(person.getId(), id, SEASON.plusYears(1), SEASON.plusYears(2), null));
        assertThat(catalog.list(caller("admin-a"), admin.getId()).stream().filter(category -> category.id().equals(id)).findFirst().orElseThrow().fees())
                .extracting(FeeView::used).containsExactly(false, true);
        assertThatThrownBy(() -> catalog.correctFee(caller("admin-a"), admin.getId(), id, fixed.id(), new CorrectFee(fixed.version(), "130", "Naknadna izmjena")))
                .isInstanceOf(IllegalStateException.class);

        // A retired category keeps its memberships, but takes no new prices or requests; its name is free again.
        assertThatThrownBy(() -> catalog.retire(caller("admin-a"), admin.getId(), id, new Retire(-1L))).isInstanceOf(OptimisticLockException.class);
        assertThatThrownBy(() -> catalog.retire(caller("operator-a"), operator.getId(), id, new Retire(corrected.version()))).isInstanceOf(AccessDeniedException.class);
        var retired = catalog.retire(caller("admin-a"), admin.getId(), id, new Retire(corrected.version()));
        assertThat(retired.retiredAt()).isNotNull();
        assertThatThrownBy(() -> catalog.retire(caller("admin-a"), admin.getId(), id, new Retire(retired.version()))).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> catalog.setFee(caller("admin-a"), admin.getId(), id, new SetFee(SEASON.plusYears(2), "130"))).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> registry.request(caller("operator-a"), operator.getId(),
                new Request(person.getId(), id, SEASON.plusYears(2), SEASON.plusYears(3), null))).isInstanceOf(IllegalStateException.class);
        assertThat(catalog.create(caller("admin-a"), admin.getId(), new CreateCategory("Redovni članovi")).id()).isNotEqualTo(id);
        assertThat(registry.list(caller("operator-a"), operator.getId(), "", null, null, 0).items()).hasSize(1);

        assertThat(em.createQuery("select e.action from MembershipEvent e where e.organization = :organization and e.category is not null",
                MembershipEvent.Action.class).setParameter("organization", a).getResultList()).containsExactlyInAnyOrder(
                MembershipEvent.Action.CATEGORY_CREATED, MembershipEvent.Action.FEE_SET, MembershipEvent.Action.FEE_SET,
                MembershipEvent.Action.CATEGORY_CREATED, MembershipEvent.Action.FEE_CORRECTED, MembershipEvent.Action.CATEGORY_RETIRED,
                MembershipEvent.Action.CATEGORY_CREATED);
        var correction = em.createQuery("select e from MembershipEvent e where e.action = :action", MembershipEvent.class)
                .setParameter("action", MembershipEvent.Action.FEE_CORRECTED).getSingleResult();
        assertThat(correction.getPreviousAmount()).isEqualByComparingTo("120.50");
        assertThat(correction.getReason()).isEqualTo("Pogrešan unos");
    }

    @Test
    void membershipKeepsTheMembersIdentificationNumbersAndIsFoundByCalendarYear() throws Exception {
        var a = organization("Udruženje A");
        var admin = context(Role.ASSOCIATION_ADMIN, a, "admin-a");
        var operator = context(Role.OPERATOR, a, "operator-a");
        UUID category = category(admin, "admin-a", "Redovni", LocalDate.of(2020, 1, 1), "100");
        var person = person(operator, "Marko", "Šarić"); // born 17.05.1990.
        int year = TODAY.getYear();
        var first = LocalDate.of(year, 1, 1);
        var next = LocalDate.of(year + 1, 1, 1);

        var saved = registry.request(caller("operator-a"), operator.getId(),
                new Request(person.getId(), category, first, next, null, " 1705990100028 ", "  ab 123456 "));
        assertThat(saved.nationalId()).isEqualTo("1705990100028");
        assertThat(saved.identityCardNumber()).isEqualTo("AB 123456");
        assertThat(registry.get(caller("admin-a"), admin.getId(), saved.membership().id()).nationalId()).isEqualTo("1705990100028");
        var withoutNumbers = registry.request(caller("operator-a"), operator.getId(),
                new Request(person.getId(), category, next, LocalDate.of(year + 2, 1, 1), null, "", null));
        assertThat(withoutNumbers.nationalId()).isNull();
        assertThat(withoutNumbers.identityCardNumber()).isNull();

        for (var wrong : List.of("170599010002", "1705990100027", "0101990100005", "17059901000A8"))
            assertThatThrownBy(() -> registry.request(caller("operator-a"), operator.getId(),
                    new Request(person.getId(), category, first, next, null, wrong, null))).as(wrong).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> registry.request(caller("operator-a"), operator.getId(),
                new Request(person.getId(), category, first, next, null, null, "AB#1"))).isInstanceOf(IllegalArgumentException.class);

        // A year keeps the memberships whose period covers at least one of its days.
        assertThat(registry.list(caller("admin-a"), admin.getId(), "", null, null, year, 0).items()).extracting(View::id).containsExactly(saved.membership().id());
        assertThat(registry.list(caller("admin-a"), admin.getId(), "", null, null, year + 1, 0).items()).extracting(View::id).containsExactly(withoutNumbers.membership().id());
        assertThat(registry.list(caller("admin-a"), admin.getId(), "", null, null, year + 3, 0).items()).isEmpty();
        assertThat(registry.list(caller("admin-a"), admin.getId(), "", null, null, null, 0).items()).hasSize(2);
        assertThatThrownBy(() -> registry.list(caller("admin-a"), admin.getId(), "", null, null, 1500, 0)).isInstanceOf(IllegalArgumentException.class);

        // The numbers are never part of a list.
        mvc.perform(get("/api/v1/memberships").param("year", String.valueOf(year)).header("X-Access-Context", admin.getId()).with(login("admin-a")))
                .andExpect(status().isOk()).andExpect(jsonPath("$.items.length()").value(1))
                .andExpect(content().string(org.hamcrest.Matchers.not(org.hamcrest.Matchers.containsString("1705990100028"))));
    }

    @Test
    void staffDecideOnRequestsAndOnlyTheAdministratorChangesAnApprovedMembership() {
        var a = organization("Udruženje A");
        var b = organization("Udruženje B");
        var admin = context(Role.ASSOCIATION_ADMIN, a, "admin-a");
        var operator = context(Role.OPERATOR, a, "operator-a");
        var adminB = context(Role.ASSOCIATION_ADMIN, b, "admin-b");
        var warden = context(Role.WARDEN, a, "warden-a");
        var system = context(Role.SYSTEM_ADMIN, null, "system");
        UUID category = category(admin, "admin-a", "Redovni", TODAY.minusYears(5), "100");
        var person = person(operator, "Marko", "Šarić");

        var requested = registry.request(caller("operator-a"), operator.getId(),
                new Request(person.getId(), category, TODAY.minusDays(10), TODAY.plusDays(355), "  Zahtjev predat na šalteru "));
        UUID id = requested.membership().id();
        assertThat(requested.membership().status()).isEqualTo(REQUESTED);
        assertThat(requested.membership().validity()).isEqualTo(Validity.CURRENT);
        assertThat(requested.membership().fee()).isEqualTo("100.00");
        assertThat(requested.membership().person().lastName()).isEqualTo("Šarić");
        assertThat(requested.membership().category().name()).isEqualTo("Redovni");
        assertThat(requested.note()).isEqualTo("Zahtjev predat na šalteru");
        assertThat(requested.requestedBy()).isEqualTo("operator-a");
        assertThat(requested.history()).singleElement().satisfies(entry -> {
            assertThat(entry.previousStatus()).isNull();
            assertThat(entry.newStatus()).isEqualTo(REQUESTED);
            assertThat(entry.actor()).isEqualTo("operator-a");
            assertThat(entry.actorRole()).isEqualTo(Role.OPERATOR);
        });

        assertThat(registry.list(caller("admin-a"), admin.getId(), "saric marko", null, null, 0).items()).extracting(View::id).containsExactly(id);
        assertThat(registry.list(caller("admin-a"), admin.getId(), "", REQUESTED, person.getId(), 0).items()).hasSize(1);
        assertThat(registry.list(caller("admin-a"), admin.getId(), "", APPROVED, null, 0).items()).isEmpty();
        assertThat(registry.list(caller("admin-a"), admin.getId(), "", null, UUID.randomUUID(), 0).items()).isEmpty();
        assertThat(registry.list(caller("admin-a"), admin.getId(), "petrovic", null, null, 0).items()).isEmpty();

        long version = requested.membership().version();
        assertThatThrownBy(() -> registry.changeStatus(caller("operator-a"), operator.getId(), id, new ChangeStatus(-1L, APPROVED, null))).isInstanceOf(OptimisticLockException.class);
        assertThatThrownBy(() -> registry.changeStatus(caller("operator-a"), operator.getId(), id, new ChangeStatus(version, null, null))).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> registry.changeStatus(caller("operator-a"), operator.getId(), id, new ChangeStatus(version, REJECTED, " "))).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> registry.changeStatus(caller("operator-a"), operator.getId(), id, new ChangeStatus(version, SUSPENDED, "Preskočen korak"))).isInstanceOf(IllegalStateException.class);
        var approved = registry.changeStatus(caller("operator-a"), operator.getId(), id, new ChangeStatus(version, APPROVED, null));
        assertThat(approved.membership().status()).isEqualTo(APPROVED);
        assertThat(approved.membership().version()).isGreaterThan(version);

        // An approved membership is suspended, restored and terminated by the administrator, always with a reason.
        assertThatThrownBy(() -> registry.changeStatus(caller("operator-a"), operator.getId(), id,
                new ChangeStatus(approved.membership().version(), SUSPENDED, "Odluka uprave"))).isInstanceOf(AccessDeniedException.class);
        assertThatThrownBy(() -> registry.changeStatus(caller("admin-a"), admin.getId(), id,
                new ChangeStatus(approved.membership().version(), SUSPENDED, null))).isInstanceOf(IllegalArgumentException.class);
        var suspended = registry.changeStatus(caller("admin-a"), admin.getId(), id, new ChangeStatus(approved.membership().version(), SUSPENDED, "Odluka uprave"));
        assertThat(suspended.membership().status()).isEqualTo(SUSPENDED);
        assertThatThrownBy(() -> registry.changeStatus(caller("operator-a"), operator.getId(), id,
                new ChangeStatus(suspended.membership().version(), APPROVED, "Greška"))).isInstanceOf(AccessDeniedException.class);
        var restored = registry.changeStatus(caller("admin-a"), admin.getId(), id, new ChangeStatus(suspended.membership().version(), APPROVED, "Suspenzija ukinuta"));
        assertThatThrownBy(() -> registry.changeStatus(caller("admin-a"), admin.getId(), id,
                new ChangeStatus(restored.membership().version(), TERMINATED, " "))).isInstanceOf(IllegalArgumentException.class);
        var terminated = registry.changeStatus(caller("admin-a"), admin.getId(), id, new ChangeStatus(restored.membership().version(), TERMINATED, "Istupanje na lični zahtjev"));
        assertThatThrownBy(() -> registry.changeStatus(caller("admin-a"), admin.getId(), id,
                new ChangeStatus(terminated.membership().version(), APPROVED, "Ponovno otvaranje"))).isInstanceOf(IllegalStateException.class);
        assertThat(terminated.history()).extracting(HistoryView::newStatus).containsExactly(REQUESTED, APPROVED, SUSPENDED, APPROVED, TERMINATED);
        assertThat(terminated.history()).extracting(HistoryView::previousStatus).containsExactly(null, REQUESTED, APPROVED, SUSPENDED, APPROVED);
        assertThat(terminated.history().get(4)).satisfies(entry -> {
            assertThat(entry.reason()).isEqualTo("Istupanje na lični zahtjev");
            assertThat(entry.actor()).isEqualTo("admin-a");
            assertThat(entry.actorRole()).isEqualTo(Role.ASSOCIATION_ADMIN);
        });

        // A request is also rejected with a reason or cancelled; a closed record is never reopened.
        var upcoming = registry.request(caller("admin-a"), admin.getId(), new Request(person.getId(), category, TODAY.plusYears(1), TODAY.plusYears(2), null));
        assertThat(upcoming.membership().validity()).isEqualTo(Validity.UPCOMING);
        var rejected = registry.changeStatus(caller("operator-a"), operator.getId(), upcoming.membership().id(),
                new ChangeStatus(upcoming.membership().version(), REJECTED, "Nepotpuna dokumentacija"));
        assertThat(rejected.membership().status()).isEqualTo(REJECTED);
        assertThatThrownBy(() -> registry.changeStatus(caller("admin-a"), admin.getId(), upcoming.membership().id(),
                new ChangeStatus(rejected.membership().version(), APPROVED, null))).isInstanceOf(IllegalStateException.class);
        var past = registry.request(caller("operator-a"), operator.getId(), new Request(person.getId(), category, TODAY.minusYears(3), TODAY.minusYears(2), null));
        assertThat(past.membership().validity()).isEqualTo(Validity.EXPIRED);
        assertThat(registry.changeStatus(caller("operator-a"), operator.getId(), past.membership().id(),
                new ChangeStatus(past.membership().version(), CANCELLED, null)).membership().status()).isEqualTo(CANCELLED);

        // Another association, the system level and wardens have no access.
        assertThat(registry.list(caller("admin-b"), adminB.getId(), "", null, null, 0).items()).isEmpty();
        assertThatThrownBy(() -> registry.get(caller("admin-b"), adminB.getId(), id)).isInstanceOf(EntityNotFoundException.class);
        assertThatThrownBy(() -> registry.changeStatus(caller("admin-b"), adminB.getId(), upcoming.membership().id(),
                new ChangeStatus(rejected.membership().version(), APPROVED, null))).isInstanceOf(EntityNotFoundException.class);
        assertThatThrownBy(() -> registry.list(caller("system"), system.getId(), "", null, null, 0)).isInstanceOf(AccessDeniedException.class);
        assertThatThrownBy(() -> registry.list(caller("warden-a"), warden.getId(), "", null, null, 0)).isInstanceOf(AccessDeniedException.class);
        assertThatThrownBy(() -> catalog.list(caller("warden-a"), warden.getId())).isInstanceOf(AccessDeniedException.class);
        assertThatThrownBy(() -> registry.list(caller("admin-b"), admin.getId(), "", null, null, 0)).isInstanceOf(AccessDeniedException.class);
    }

    @Test
    void approvedAndSuspendedMembershipsOfOnePersonDoNotOverlapInOneAssociation() {
        var a = organization("Udruženje A");
        var b = organization("Udruženje B");
        var admin = context(Role.ASSOCIATION_ADMIN, a, "admin-a");
        var operator = context(Role.OPERATOR, a, "operator-a");
        var adminB = context(Role.ASSOCIATION_ADMIN, b, "admin-b");
        UUID categoryA = category(admin, "admin-a", "Redovni", SEASON, "100");
        UUID categoryB = category(adminB, "admin-b", "Redovni", SEASON, "80");
        var person = person(operator, "Marko", "Šarić");
        em.persist(new PersonRegistration(person, adminB, Instant.now()));
        var stranger = person(adminB, "Petar", "Ilić");
        em.flush();

        // Requests may overlap; only one of them can be approved.
        var first = registry.request(caller("operator-a"), operator.getId(), new Request(person.getId(), categoryA, SEASON, SEASON.plusYears(1), null));
        var inside = registry.request(caller("operator-a"), operator.getId(), new Request(person.getId(), categoryA, SEASON.plusMonths(3), SEASON.plusMonths(9), null));
        var approved = registry.changeStatus(caller("operator-a"), operator.getId(), first.membership().id(), new ChangeStatus(first.membership().version(), APPROVED, null));
        assertThatThrownBy(() -> registry.changeStatus(caller("operator-a"), operator.getId(), inside.membership().id(),
                new ChangeStatus(inside.membership().version(), APPROVED, null))).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> registry.request(caller("operator-a"), operator.getId(),
                new Request(person.getId(), categoryA, SEASON.plusMonths(11), SEASON.plusYears(2), null))).isInstanceOf(IllegalStateException.class);

        // The end date is the first day that is not covered, so the next season follows without a gap.
        var next = registry.request(caller("operator-a"), operator.getId(), new Request(person.getId(), categoryA, SEASON.plusYears(1), SEASON.plusYears(2), null));
        assertThat(registry.changeStatus(caller("admin-a"), admin.getId(), next.membership().id(),
                new ChangeStatus(next.membership().version(), APPROVED, null)).membership().status()).isEqualTo(APPROVED);

        // A suspended membership still holds its period; a terminated one releases it.
        var suspended = registry.changeStatus(caller("admin-a"), admin.getId(), first.membership().id(),
                new ChangeStatus(approved.membership().version(), SUSPENDED, "Odluka uprave"));
        assertThatThrownBy(() -> registry.changeStatus(caller("operator-a"), operator.getId(), inside.membership().id(),
                new ChangeStatus(inside.membership().version(), APPROVED, null))).isInstanceOf(IllegalStateException.class);
        registry.changeStatus(caller("admin-a"), admin.getId(), first.membership().id(),
                new ChangeStatus(suspended.membership().version(), TERMINATED, "Istupanje"));
        assertThat(registry.changeStatus(caller("operator-a"), operator.getId(), inside.membership().id(),
                new ChangeStatus(inside.membership().version(), APPROVED, null)).membership().status()).isEqualTo(APPROVED);

        // Memberships in different associations may overlap, each within the association that keeps the person.
        var elsewhere = registry.request(caller("admin-b"), adminB.getId(), new Request(person.getId(), categoryB, SEASON, SEASON.plusYears(1), null));
        assertThat(elsewhere.membership().fee()).isEqualTo("80.00");
        assertThat(registry.changeStatus(caller("admin-b"), adminB.getId(), elsewhere.membership().id(),
                new ChangeStatus(elsewhere.membership().version(), APPROVED, null)).membership().status()).isEqualTo(APPROVED);
        assertThatThrownBy(() -> registry.request(caller("operator-a"), operator.getId(),
                new Request(stranger.getId(), categoryA, SEASON, SEASON.plusYears(1), null))).isInstanceOf(EntityNotFoundException.class);
        assertThatThrownBy(() -> registry.request(caller("admin-b"), adminB.getId(),
                new Request(stranger.getId(), categoryA, SEASON, SEASON.plusYears(1), null))).isInstanceOf(EntityNotFoundException.class);
        assertThatThrownBy(() -> registry.request(caller("operator-a"), operator.getId(),
                new Request(null, categoryA, SEASON, SEASON.plusYears(1), null))).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void requestKeepsThePriceListVersionOfItsFirstDay() {
        var a = organization("Udruženje A");
        var admin = context(Role.ASSOCIATION_ADMIN, a, "admin-a");
        var operator = context(Role.OPERATOR, a, "operator-a");
        UUID category = category(admin, "admin-a", "Redovni", SEASON, "100");
        catalog.setFee(caller("admin-a"), admin.getId(), category, new SetFee(SEASON.plusYears(1), "120"));
        var person = person(operator, "Marko", "Šarić");

        var thisSeason = registry.request(caller("operator-a"), operator.getId(), new Request(person.getId(), category, SEASON.plusMonths(5), SEASON.plusYears(1), null));
        assertThat(thisSeason.membership().fee()).isEqualTo("100.00");
        assertThat(registry.request(caller("operator-a"), operator.getId(), new Request(person.getId(), category, SEASON.plusYears(1), SEASON.plusYears(2), null))
                .membership().fee()).isEqualTo("120.00");
        // Without a price on its first day, a period takes the first price introduced during it; with none, it is refused.
        assertThat(registry.request(caller("operator-a"), operator.getId(), new Request(person.getId(), category, SEASON.minusMonths(2), SEASON.plusMonths(10), null))
                .membership().fee()).isEqualTo("100.00");
        assertThatThrownBy(() -> registry.request(caller("operator-a"), operator.getId(),
                new Request(person.getId(), category, SEASON.minusYears(1), SEASON, null))).isInstanceOf(IllegalStateException.class);

        // A later price change applies to new requests only; the earlier request keeps its amount.
        catalog.setFee(caller("admin-a"), admin.getId(), category, new SetFee(SEASON.plusMonths(2), "110"));
        assertThat(registry.get(caller("operator-a"), operator.getId(), thisSeason.membership().id()).membership().fee()).isEqualTo("100.00");
        assertThat(registry.request(caller("operator-a"), operator.getId(), new Request(person.getId(), category, SEASON.plusMonths(5), SEASON.plusYears(1), null))
                .membership().fee()).isEqualTo("110.00");
    }

    @Test
    void domainRejectsInvalidPeriodsAmountsAndAuthors() {
        assertThat(MembershipFee.parse(" 120.5 ")).isEqualByComparingTo("120.50");
        assertThat(MembershipFee.parse("120").scale()).isEqualTo(2);
        var a = organization("Udruženje A");
        var b = organization("Udruženje B");
        var admin = context(Role.ASSOCIATION_ADMIN, a, "admin-a");
        var operator = context(Role.OPERATOR, a, "operator-a");
        var warden = context(Role.WARDEN, a, "warden-a");
        var system = context(Role.SYSTEM_ADMIN, null, "system");
        var adminB = context(Role.ASSOCIATION_ADMIN, b, "admin-b");
        var now = Instant.now();
        for (var author : new RoleAssignment[] {operator, warden, system})
            assertThatThrownBy(() -> new MembershipCategory(author, "Redovni")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new MembershipCategory(admin, "x".repeat(101))).isInstanceOf(IllegalArgumentException.class);
        var category = new MembershipCategory(admin, "Redovni");
        assertThatThrownBy(() -> new MembershipFee(category, operator, SEASON, "100", now)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new MembershipFee(category, adminB, SEASON, "100", now)).isInstanceOf(IllegalArgumentException.class);
        var fee = new MembershipFee(category, admin, SEASON, "100", now);
        assertThat(category.feeOn(SEASON)).contains(fee);
        assertThat(category.feeOn(SEASON.minusDays(1))).isEmpty();
        assertThat(category.feeFor(SEASON.minusDays(1), SEASON.plusDays(1))).contains(fee);
        assertThat(category.feeFor(SEASON.minusYears(1), SEASON)).isEmpty();

        var person = new Person("Ana", "Marić", LocalDate.of(1990, 5, 17), "BA", null, null, TODAY);
        assertThatThrownBy(() -> new Membership(person, warden, category, SEASON, SEASON.plusYears(1), null, now)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new Membership(person, adminB, category, SEASON, SEASON.plusYears(1), null, now)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new Membership(person, operator, category, SEASON, SEASON, null, now)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new Membership(person, operator, category, SEASON.plusDays(1), SEASON, null, now)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new Membership(person, operator, category, null, SEASON, null, now)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new Membership(person, operator, category, SEASON, SEASON.plusYears(1), "x".repeat(1001), now)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new Membership(person, operator, category, SEASON.minusYears(1), SEASON, null, now)).isInstanceOf(IllegalStateException.class);

        var membership = new Membership(person, operator, category, SEASON, SEASON.plusYears(1), null, now);
        assertThat(membership.getFee()).isSameAs(fee);
        assertThat(membership.occupies(SEASON, SEASON.plusYears(1))).isFalse();
        assertThat(membership.change(APPROVED, now)).isEqualTo(REQUESTED);
        assertThat(membership.occupies(SEASON.plusMonths(11), SEASON.plusYears(2))).isTrue();
        assertThat(membership.occupies(SEASON.plusYears(1), SEASON.plusYears(2))).isFalse();
        assertThat(membership.occupies(SEASON.minusYears(1), SEASON)).isFalse();
        assertThatThrownBy(() -> membership.change(REJECTED, now)).isInstanceOf(IllegalStateException.class);
        assertThat(membership.getStatus()).isEqualTo(APPROVED);
    }

    @Test
    void httpRequiresCsrfAndSecondFactorAndExchangesCalendarDatesAndExactAmounts() throws Exception {
        var a = organization("Udruženje A");
        var admin = context(Role.ASSOCIATION_ADMIN, a, "admin-a");
        var operator = context(Role.OPERATOR, a, "operator-a");
        var person = person(operator, "Marko", "Šarić");
        String name = "{\"name\":\"Redovni\"}";
        mvc.perform(post("/api/v1/membership-categories").header("X-Access-Context", admin.getId()).with(login("admin-a"))
                .contentType("application/json").content(name)).andExpect(status().isForbidden());
        mvc.perform(post("/api/v1/membership-categories").header("X-Access-Context", operator.getId()).with(csrf()).with(login("operator-a"))
                .contentType("application/json").content(name)).andExpect(status().isForbidden()).andExpect(jsonPath("$.reauthenticate").doesNotExist());
        String category = read(mvc.perform(post("/api/v1/membership-categories").header("X-Access-Context", admin.getId()).with(csrf()).with(login("admin-a"))
                        .contentType("application/json").content(name))
                .andExpect(status().isCreated()).andExpect(jsonPath("$.name").value("Redovni"))
                .andExpect(header().string("Cache-Control", "no-store")).andReturn(), "$.id");
        mvc.perform(post("/api/v1/membership-categories/" + category + "/fees").header("X-Access-Context", admin.getId()).with(csrf()).with(login("admin-a"))
                        .contentType("application/json").content("{\"validFrom\":\"2020-01-01\",\"amount\":\"12,5\"}"))
                .andExpect(status().isBadRequest());
        mvc.perform(post("/api/v1/membership-categories/" + category + "/fees").header("X-Access-Context", admin.getId()).with(csrf()).with(login("admin-a"))
                        .contentType("application/json").content("{\"validFrom\":\"2020-01-01\",\"amount\":\"100\"}"))
                .andExpect(status().isCreated()).andExpect(jsonPath("$.fees[0].amount").value("100.00"))
                .andExpect(jsonPath("$.fees[0].validFrom").value("2020-01-01")).andExpect(jsonPath("$.fees[0].used").value(false));
        mvc.perform(get("/api/v1/membership-categories").header("X-Access-Context", operator.getId()).with(login("operator-a")))
                .andExpect(status().isOk()).andExpect(jsonPath("$[0].id").value(category));

        String request = "{\"personId\":\"" + person.getId() + "\",\"categoryId\":\"" + category + "\",\"startDate\":\"2027-01-01\",\"endDate\":\"2028-01-01\"}";
        mvc.perform(post("/api/v1/memberships").header("X-Access-Context", operator.getId()).with(csrf()).with(login("operator-a"))
                        .contentType("application/json").content(request.replace("2028-01-01", "01.01.2028.")))
                .andExpect(status().isBadRequest());
        // Everyday records do not need a login repeated within the last five minutes.
        var created = mvc.perform(post("/api/v1/memberships").header("X-Access-Context", operator.getId()).with(csrf())
                        .with(oidcLogin().idToken(t -> t.subject("operator-a").claim("iss", ISSUER)
                                .claim("auth_time", Instant.now().minusSeconds(1200).getEpochSecond())))
                        .contentType("application/json").content(request))
                .andExpect(status().isCreated()).andExpect(jsonPath("$.membership.status").value("REQUESTED"))
                .andExpect(jsonPath("$.membership.startDate").value("2027-01-01")).andExpect(jsonPath("$.membership.endDate").value("2028-01-01"))
                .andExpect(jsonPath("$.membership.fee").value("100.00")).andExpect(jsonPath("$.history[0].newStatus").value("REQUESTED"))
                .andExpect(header().string("Cache-Control", "no-store")).andReturn();
        String id = read(created, "$.membership.id");
        mvc.perform(get("/api/v1/memberships").param("status", "REQUESTED").param("search", "saric").header("X-Access-Context", operator.getId())
                        .with(login("operator-a")))
                .andExpect(status().isOk()).andExpect(jsonPath("$.items[0].id").value(id)).andExpect(jsonPath("$.hasNext").value(false));
        mvc.perform(get("/api/v1/memberships").param("status", "UNKNOWN").header("X-Access-Context", operator.getId()).with(login("operator-a")))
                .andExpect(status().isBadRequest());
        mvc.perform(post("/api/v1/memberships/" + id + "/status").header("X-Access-Context", operator.getId()).with(csrf()).with(login("operator-a"))
                        .contentType("application/json").content("{\"version\":0,\"status\":\"APPROVED\"}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.membership.status").value("APPROVED")).andExpect(jsonPath("$.history.length()").value(2));
        mvc.perform(post("/api/v1/memberships/" + id + "/status").header("X-Access-Context", operator.getId()).with(csrf()).with(login("operator-a"))
                        .contentType("application/json").content("{\"version\":1,\"status\":\"SUSPENDED\",\"reason\":\"Odluka uprave\"}"))
                .andExpect(status().isForbidden());
        mvc.perform(post("/api/v1/memberships/" + id + "/status").header("X-Access-Context", admin.getId()).with(csrf()).with(login("admin-a"))
                        .contentType("application/json").content("{\"version\":0,\"status\":\"SUSPENDED\",\"reason\":\"Odluka uprave\"}"))
                .andExpect(status().isConflict());
        mvc.perform(get("/api/v1/memberships/" + id).header("X-Access-Context", admin.getId()).with(login("admin-a")))
                .andExpect(status().isOk()).andExpect(jsonPath("$.requestedBy").value("operator-a"));
        mvc.perform(get("/api/v1/memberships/" + UUID.randomUUID()).header("X-Access-Context", admin.getId()).with(login("admin-a")))
                .andExpect(status().isNotFound());
    }

    private UUID category(RoleAssignment admin, String subject, String name, LocalDate validFrom, String amount) {
        UUID id = catalog.create(caller(subject), admin.getId(), new CreateCategory(name)).id();
        catalog.setFee(caller(subject), admin.getId(), id, new SetFee(validFrom, amount));
        return id;
    }
    private Person person(RoleAssignment staff, String firstName, String lastName) {
        var person = new Person(firstName, lastName, LocalDate.of(1990, 5, 17), "BA", null, null, TODAY);
        em.persist(person);
        em.persist(new PersonRegistration(person, staff, Instant.now()));
        em.flush();
        return person;
    }
    private String read(MvcResult result, String path) throws Exception {
        return com.jayway.jsonpath.JsonPath.read(result.getResponse().getContentAsString(StandardCharsets.UTF_8), path);
    }
    private RequestPostProcessor login(String subject) {
        return oidcLogin().idToken(t -> t.subject(subject).claim("iss", ISSUER));
    }
    private OperationalAccess.Caller caller(String subject) { return new OperationalAccess.Caller(ISSUER, subject); }
    private Organization organization(String name) { var o = new Organization(name, OrganizationType.ASSOCIATION, null, null); em.persist(o); return o; }
    private RoleAssignment context(Role role, Organization organization, String subject) {
        var user = new ApplicationUser(ISSUER, subject);
        user.updateProfile(subject, true);
        em.persist(user);
        var grant = new RoleAssignment(user, role, organization, Instant.now().minusSeconds(60), null);
        em.persist(grant); em.flush(); return grant;
    }
}
