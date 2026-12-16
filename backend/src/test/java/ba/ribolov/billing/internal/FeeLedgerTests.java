package ba.ribolov.billing.internal;

import ba.ribolov.access.api.OperationalAccess;
import ba.ribolov.access.api.Role;
import ba.ribolov.access.model.ApplicationUser;
import ba.ribolov.access.model.RoleAssignment;
import ba.ribolov.billing.internal.application.FeeLedger;
import ba.ribolov.billing.internal.application.FeeLedger.Decide;
import ba.ribolov.billing.internal.application.FeeLedger.PaymentView;
import ba.ribolov.billing.internal.application.FeeLedger.RecordPayment;
import ba.ribolov.billing.internal.application.FeeLedger.Reverse;
import ba.ribolov.billing.internal.application.FeeLedger.View;
import ba.ribolov.billing.model.Obligation;
import ba.ribolov.billing.model.Obligation.State;
import ba.ribolov.billing.model.Payment;
import ba.ribolov.membership.internal.application.MembershipCatalog;
import ba.ribolov.membership.internal.application.MembershipCatalog.CategoryView;
import ba.ribolov.membership.internal.application.MembershipCatalog.CreateCategory;
import ba.ribolov.membership.internal.application.MembershipCatalog.SetExemption;
import ba.ribolov.membership.internal.application.MembershipCatalog.SetFee;
import ba.ribolov.membership.internal.application.MembershipRegistry;
import ba.ribolov.membership.internal.application.MembershipRegistry.ChangeStatus;
import ba.ribolov.membership.internal.application.MembershipRegistry.Request;
import ba.ribolov.membership.model.Membership;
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
import static ba.ribolov.billing.model.Payment.Method.BANK_TRANSFER;
import static ba.ribolov.billing.model.Payment.Method.CASH;
import static ba.ribolov.membership.model.MembershipStatus.*;
import static org.assertj.core.api.Assertions.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest
@ActiveProfiles("test")
@AutoConfigureMockMvc
@Transactional
class FeeLedgerTests {
    private static final String ISSUER = "https://identity.example.test";
    private static final LocalDate TODAY = LocalDate.now(ZoneId.of("Europe/Sarajevo"));
    private static final LocalDate SEASON = TODAY.withDayOfYear(1);
    @Autowired EntityManager em;
    @Autowired MembershipCatalog catalog;
    @Autowired MembershipRegistry registry;
    @Autowired FeeLedger ledger;
    @Autowired MockMvc mvc;

    @Test
    void approvalOpensTheObligationAndStaffRecordOneFullPayment() {
        var a = organization("Udruženje A");
        var admin = context(Role.ASSOCIATION_ADMIN, a, "admin-a");
        var operator = context(Role.OPERATOR, a, "operator-a");
        UUID category = category(admin, "admin-a", "Redovni", TODAY.minusYears(5), "100", false);
        var marko = person(operator, "Marko", "Šarić");

        // A request owes nothing; its approval opens the obligation with the price of the request.
        var requested = registry.request(caller("operator-a"), operator.getId(), new Request(marko.getId(), category, TODAY.minusDays(10), TODAY.plusDays(355), null));
        UUID membership = requested.membership().id();
        assertThat(ledger.list(caller("operator-a"), operator.getId(), "", null, membership, 0).items()).isEmpty();
        var approved = registry.changeStatus(caller("operator-a"), operator.getId(), membership, new ChangeStatus(requested.membership().version(), APPROVED, null));
        var opened = ledger.list(caller("operator-a"), operator.getId(), "", null, membership, 0).items();
        assertThat(opened).singleElement().satisfies(view -> {
            assertThat(view.amount()).isEqualTo("100.00");
            assertThat(view.state()).isEqualTo(State.UNSETTLED);
            // Approved after the period began, so the fee is due on the day of approval.
            assertThat(view.dueDate()).isEqualTo(TODAY);
            assertThat(view.overdue()).isFalse();
            assertThat(view.activeMembership()).isFalse();
            assertThat(view.person().lastName()).isEqualTo("Šarić");
            assertThat(view.membership().category()).isEqualTo("Redovni");
            assertThat(view.membership().status()).isEqualTo(APPROVED);
        });
        UUID id = opened.get(0).id();
        // Restoring a suspended membership is not a new approval and opens nothing.
        var suspended = registry.changeStatus(caller("admin-a"), admin.getId(), membership, new ChangeStatus(approved.membership().version(), SUSPENDED, "Odluka uprave"));
        registry.changeStatus(caller("admin-a"), admin.getId(), membership, new ChangeStatus(suspended.membership().version(), APPROVED, "Suspenzija ukinuta"));
        assertThat(em.createQuery("select count(o) from Obligation o where o.membership.id = :id", Long.class).setParameter("id", membership).getSingleResult()).isEqualTo(1);

        // Only the full amount of real money, collected by today, with its receipt or bank reference.
        for (var invalid : List.of(cash("90", "B-17"), cash("100,00", "B-17"), cash("100.001", "B-17"),
                new RecordPayment(null, "100", TODAY, "B-17", null), new RecordPayment(CASH, "100", TODAY.plusDays(1), "B-17", null),
                new RecordPayment(CASH, "100", null, "B-17", null), cash("100", " "), cash("100", "x".repeat(101)),
                new RecordPayment(CASH, "100", TODAY, "B-17", "x".repeat(1001))))
            assertThatThrownBy(() -> ledger.record(caller("operator-a"), operator.getId(), id, UUID.randomUUID(), invalid))
                    .as(String.valueOf(invalid)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> ledger.record(caller("operator-a"), operator.getId(), id, null, cash("100", "B-17"))).isInstanceOf(IllegalArgumentException.class);

        UUID key = UUID.randomUUID();
        var recorded = ledger.record(caller("operator-a"), operator.getId(), id, key, new RecordPayment(CASH, "100", TODAY, "  B-17 ", " Uplata na šalteru "));
        assertThat(recorded.repeated()).isFalse();
        var paid = recorded.details();
        assertThat(paid.obligation().state()).isEqualTo(State.SETTLED);
        assertThat(paid.obligation().activeMembership()).isTrue();
        assertThat(paid.payments()).singleElement().satisfies(payment -> {
            assertThat(payment.method()).isEqualTo(CASH);
            assertThat(payment.amount()).isEqualTo("100.00");
            assertThat(payment.collectedOn()).isEqualTo(TODAY);
            assertThat(payment.reference()).isEqualTo("B-17");
            assertThat(payment.note()).isEqualTo("Uplata na šalteru");
            assertThat(payment.recordedBy()).isEqualTo("operator-a");
            assertThat(payment.recordedByRole()).isEqualTo(Role.OPERATOR);
            assertThat(payment.reversedAt()).isNull();
        });

        // The same submission repeated returns the payment already recorded; the key with other data is refused.
        var repeated = ledger.record(caller("operator-a"), operator.getId(), id, key, new RecordPayment(CASH, "100.00", TODAY, "B-17", "Uplata na šalteru"));
        assertThat(repeated.repeated()).isTrue();
        assertThat(repeated.details().payments()).hasSize(1);
        assertThatThrownBy(() -> ledger.record(caller("operator-a"), operator.getId(), id, key, cash("100", "B-18"))).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> ledger.record(caller("admin-a"), admin.getId(), id, UUID.randomUUID(),
                new RecordPayment(BANK_TRANSFER, "100", TODAY, "TX-1", null))).isInstanceOf(IllegalStateException.class);

        // Only the administrator reverses a wrongly entered payment, once, with a reason; the obligation is owed again.
        PaymentView first = paid.payments().get(0);
        assertThatThrownBy(() -> ledger.reverse(caller("operator-a"), operator.getId(), id, first.id(), new Reverse(first.version(), "Pogrešna osoba")))
                .isInstanceOf(AccessDeniedException.class);
        assertThatThrownBy(() -> ledger.reverse(caller("admin-a"), admin.getId(), id, first.id(), new Reverse(-1L, "Pogrešna osoba")))
                .isInstanceOf(OptimisticLockException.class);
        assertThatThrownBy(() -> ledger.reverse(caller("admin-a"), admin.getId(), id, first.id(), new Reverse(first.version(), " ")))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> ledger.reverse(caller("admin-a"), admin.getId(), id, UUID.randomUUID(), new Reverse(first.version(), "Pogrešna osoba")))
                .isInstanceOf(EntityNotFoundException.class);
        var reversed = ledger.reverse(caller("admin-a"), admin.getId(), id, first.id(), new Reverse(first.version(), "Pogrešan datum naplate"));
        assertThat(reversed.obligation().state()).isEqualTo(State.UNSETTLED);
        assertThat(reversed.obligation().activeMembership()).isFalse();
        assertThat(reversed.payments()).singleElement().satisfies(payment -> {
            assertThat(payment.reversedAt()).isNotNull();
            assertThat(payment.reversedBy()).isEqualTo("admin-a");
            assertThat(payment.reversalReason()).isEqualTo("Pogrešan datum naplate");
            assertThat(payment.amount()).isEqualTo("100.00");
        });
        PaymentView stale = reversed.payments().get(0);
        assertThatThrownBy(() -> ledger.reverse(caller("admin-a"), admin.getId(), id, stale.id(), new Reverse(stale.version(), "Ponovo")))
                .isInstanceOf(IllegalStateException.class);

        // The receipt of a reversed payment is free again; within a year a receipt number is used once.
        var corrected = ledger.record(caller("operator-a"), operator.getId(), id, UUID.randomUUID(), cash("100", "B-17")).details();
        assertThat(corrected.obligation().state()).isEqualTo(State.SETTLED);
        assertThat(corrected.payments()).hasSize(2);
        UUID second = approve(operator, "operator-a", person(operator, "Ana", "Marić"), category, TODAY.minusDays(10), TODAY.plusDays(355));
        assertThatThrownBy(() -> ledger.record(caller("operator-a"), operator.getId(), second, UUID.randomUUID(), cash("100", "b-17")))
                .isInstanceOf(IllegalStateException.class);
        ledger.record(caller("operator-a"), operator.getId(), second, UUID.randomUUID(), new RecordPayment(BANK_TRANSFER, "100", TODAY, "B-17", null));
        UUID third = approve(operator, "operator-a", person(operator, "Ivo", "Kovač"), category, TODAY.minusDays(10), TODAY.plusDays(355));
        assertThatThrownBy(() -> ledger.record(caller("operator-a"), operator.getId(), third, UUID.randomUUID(),
                new RecordPayment(BANK_TRANSFER, "100", TODAY, "b-17", null))).isInstanceOf(IllegalStateException.class);
        assertThat(ledger.record(caller("operator-a"), operator.getId(), third, UUID.randomUUID(),
                new RecordPayment(CASH, "100", TODAY.minusYears(1), "B-17", null)).details().obligation().state()).isEqualTo(State.SETTLED);
    }

    @Test
    void administratorExemptsOrClosesAnUnpaidObligationOnceWithAReason() {
        var a = organization("Udruženje A");
        var b = organization("Udruženje B");
        var admin = context(Role.ASSOCIATION_ADMIN, a, "admin-a");
        var operator = context(Role.OPERATOR, a, "operator-a");
        var adminB = context(Role.ASSOCIATION_ADMIN, b, "admin-b");
        var warden = context(Role.WARDEN, a, "warden-a");
        var system = context(Role.SYSTEM_ADMIN, null, "system");
        UUID regular = category(admin, "admin-a", "Redovni", SEASON, "100", false);
        UUID honorary = category(admin, "admin-a", "Počasni", SEASON, "50", true);
        UUID regularFee = approve(operator, "operator-a", person(operator, "Marko", "Šarić"), regular, SEASON, SEASON.plusYears(1));
        UUID honoraryFee = approve(operator, "operator-a", person(operator, "Ana", "Marić"), honorary, SEASON, SEASON.plusYears(1));
        UUID endedFee = approve(operator, "operator-a", person(operator, "Ivo", "Kovač"), regular, SEASON, SEASON.plusYears(1));

        // Only a category marked in advance allows an exemption; the administrator sets and withdraws the mark.
        var regularView = ledger.get(caller("admin-a"), admin.getId(), regularFee).obligation();
        assertThat(regularView.exemptionAllowed()).isFalse();
        assertThatThrownBy(() -> ledger.exempt(caller("admin-a"), admin.getId(), regularFee, new Decide(regularView.version(), "Socijalni slučaj")))
                .isInstanceOf(IllegalStateException.class);
        CategoryView unmarked = catalog.list(caller("admin-a"), admin.getId()).stream().filter(view -> view.id().equals(regular)).findFirst().orElseThrow();
        assertThatThrownBy(() -> catalog.setExemption(caller("operator-a"), operator.getId(), regular, new SetExemption(unmarked.version(), true)))
                .isInstanceOf(AccessDeniedException.class);
        assertThatThrownBy(() -> catalog.setExemption(caller("admin-a"), admin.getId(), regular, new SetExemption(-1L, true)))
                .isInstanceOf(OptimisticLockException.class);
        var marked = catalog.setExemption(caller("admin-a"), admin.getId(), regular, new SetExemption(unmarked.version(), true));
        assertThat(marked.exemptionAllowed()).isTrue();
        assertThat(ledger.get(caller("admin-a"), admin.getId(), regularFee).obligation().exemptionAllowed()).isTrue();
        assertThatThrownBy(() -> catalog.setExemption(caller("admin-a"), admin.getId(), regular, new SetExemption(marked.version(), true)))
                .isInstanceOf(IllegalStateException.class);
        assertThat(catalog.setExemption(caller("admin-a"), admin.getId(), regular, new SetExemption(marked.version(), false)).exemptionAllowed()).isFalse();

        var honoraryView = ledger.get(caller("operator-a"), operator.getId(), honoraryFee).obligation();
        assertThat(honoraryView.exemptionAllowed()).isTrue();
        assertThat(honoraryView.amount()).isEqualTo("50.00");
        assertThatThrownBy(() -> ledger.exempt(caller("operator-a"), operator.getId(), honoraryFee, new Decide(honoraryView.version(), "Počasni član")))
                .isInstanceOf(AccessDeniedException.class);
        assertThatThrownBy(() -> ledger.exempt(caller("admin-a"), admin.getId(), honoraryFee, new Decide(honoraryView.version(), " ")))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> ledger.exempt(caller("admin-a"), admin.getId(), honoraryFee, new Decide(-1L, "Počasni član")))
                .isInstanceOf(OptimisticLockException.class);
        var exempted = ledger.exempt(caller("admin-a"), admin.getId(), honoraryFee, new Decide(honoraryView.version(), " Počasni član "));
        assertThat(exempted.obligation().state()).isEqualTo(State.EXEMPTED);
        assertThat(exempted.decidedBy()).isEqualTo("admin-a");
        assertThat(exempted.decisionReason()).isEqualTo("Počasni član");
        assertThat(exempted.decidedAt()).isNotNull();
        long exemptedVersion = exempted.obligation().version();
        assertThatThrownBy(() -> ledger.close(caller("admin-a"), admin.getId(), honoraryFee, new Decide(exemptedVersion, "Greška")))
                .isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> ledger.record(caller("operator-a"), operator.getId(), honoraryFee, UUID.randomUUID(), cash("50", "B-1")))
                .isInstanceOf(IllegalStateException.class);

        // A paid obligation is not decided on; a wrongly entered payment is reversed first.
        ledger.record(caller("operator-a"), operator.getId(), regularFee, UUID.randomUUID(), cash("100", "B-2"));
        long paidVersion = ledger.get(caller("admin-a"), admin.getId(), regularFee).obligation().version();
        assertThatThrownBy(() -> ledger.close(caller("admin-a"), admin.getId(), regularFee, new Decide(paidVersion, "Istupanje")))
                .isInstanceOf(IllegalStateException.class);

        // Closing is for a fee that is no longer expected, for example after the membership ended.
        long openVersion = ledger.get(caller("admin-a"), admin.getId(), endedFee).obligation().version();
        assertThatThrownBy(() -> ledger.close(caller("operator-a"), operator.getId(), endedFee, new Decide(openVersion, "Istupanje")))
                .isInstanceOf(AccessDeniedException.class);
        var closed = ledger.close(caller("admin-a"), admin.getId(), endedFee, new Decide(openVersion, "Članstvo prekinuto prije uplate"));
        assertThat(closed.obligation().state()).isEqualTo(State.CLOSED);
        assertThat(closed.obligation().overdue()).isFalse();
        assertThatThrownBy(() -> ledger.record(caller("operator-a"), operator.getId(), endedFee, UUID.randomUUID(), cash("100", "B-3")))
                .isInstanceOf(IllegalStateException.class);

        assertThat(ledger.list(caller("operator-a"), operator.getId(), "", State.SETTLED, null, 0).items()).extracting(View::id).containsExactly(regularFee);
        assertThat(ledger.list(caller("operator-a"), operator.getId(), "", State.EXEMPTED, null, 0).items()).extracting(View::id).containsExactly(honoraryFee);
        assertThat(ledger.list(caller("operator-a"), operator.getId(), "", State.CLOSED, null, 0).items()).extracting(View::id).containsExactly(endedFee);
        assertThat(ledger.list(caller("operator-a"), operator.getId(), "", State.UNSETTLED, null, 0).items()).isEmpty();
        assertThat(ledger.list(caller("operator-a"), operator.getId(), "saric marko", null, null, 0).items()).extracting(View::id).containsExactly(regularFee);
        assertThat(ledger.list(caller("operator-a"), operator.getId(), "", null, null, 0).items()).extracting(view -> view.person().lastName())
                .containsExactly("Kovač", "Marić", "Šarić");
        // The membership list asks for the fees of a whole page at once.
        var regularMembership = ledger.get(caller("admin-a"), admin.getId(), regularFee).obligation().membership().id();
        var honoraryMembership = ledger.get(caller("admin-a"), admin.getId(), honoraryFee).obligation().membership().id();
        assertThat(ledger.listOf(caller("operator-a"), operator.getId(), "", null, java.util.List.of(regularMembership, honoraryMembership), 0).items())
                .extracting(View::id).containsExactlyInAnyOrder(regularFee, honoraryFee);
        assertThatThrownBy(() -> ledger.listOf(caller("operator-a"), operator.getId(), "", null,
                java.util.stream.Stream.generate(UUID::randomUUID).limit(51).toList(), 0)).isInstanceOf(IllegalArgumentException.class);

        // Another association, wardens and the system level have no access.
        assertThat(ledger.list(caller("admin-b"), adminB.getId(), "", null, null, 0).items()).isEmpty();
        assertThatThrownBy(() -> ledger.get(caller("admin-b"), adminB.getId(), regularFee)).isInstanceOf(EntityNotFoundException.class);
        assertThatThrownBy(() -> ledger.record(caller("admin-b"), adminB.getId(), regularFee, UUID.randomUUID(), cash("100", "B-4")))
                .isInstanceOf(EntityNotFoundException.class);
        assertThatThrownBy(() -> ledger.close(caller("admin-b"), adminB.getId(), regularFee, new Decide(paidVersion, "Tuđa obaveza")))
                .isInstanceOf(EntityNotFoundException.class);
        assertThatThrownBy(() -> ledger.list(caller("warden-a"), warden.getId(), "", null, null, 0)).isInstanceOf(AccessDeniedException.class);
        assertThatThrownBy(() -> ledger.list(caller("system"), system.getId(), "", null, null, 0)).isInstanceOf(AccessDeniedException.class);
    }

    @Test
    void obligationKeepsThePriceOfTheRequestAndIsDueWhenThePeriodBegins() {
        var a = organization("Udruženje A");
        var b = organization("Udruženje B");
        var admin = context(Role.ASSOCIATION_ADMIN, a, "admin-a");
        var operator = context(Role.OPERATOR, a, "operator-a");
        var warden = context(Role.WARDEN, a, "warden-a");
        var adminB = context(Role.ASSOCIATION_ADMIN, b, "admin-b");
        UUID category = category(admin, "admin-a", "Redovni", TODAY.minusYears(1), "100", false);
        var person = person(operator, "Marko", "Šarić");
        var upcoming = registry.request(caller("operator-a"), operator.getId(), new Request(person.getId(), category, TODAY.plusMonths(2), TODAY.plusMonths(14), null));
        // A later price applies to later requests only.
        catalog.setFee(caller("admin-a"), admin.getId(), category, new SetFee(TODAY.plusMonths(1), "120"));
        registry.changeStatus(caller("operator-a"), operator.getId(), upcoming.membership().id(), new ChangeStatus(upcoming.membership().version(), APPROVED, null));
        var view = ledger.list(caller("operator-a"), operator.getId(), "", null, upcoming.membership().id(), 0).items().get(0);
        assertThat(view.amount()).isEqualTo("100.00");
        assertThat(view.dueDate()).isEqualTo(TODAY.plusMonths(2));
        assertThat(view.overdue()).isFalse();

        // A request owes nothing, and only staff of the association record a payment.
        var request = registry.request(caller("operator-a"), operator.getId(), new Request(person.getId(), category, TODAY.plusYears(2), TODAY.plusYears(3), null));
        var requested = em.find(Membership.class, request.membership().id());
        assertThatThrownBy(() -> new Obligation(requested, Instant.now(), TODAY)).isInstanceOf(IllegalStateException.class);
        var obligation = em.find(Obligation.class, view.id());
        for (var author : new RoleAssignment[] {warden, adminB})
            assertThatThrownBy(() -> new Payment(obligation, author, UUID.randomUUID(), CASH, "100", TODAY, "B-1", null, Instant.now(), TODAY))
                    .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> obligation.decide(Obligation.Outcome.CLOSED, operator, "Greška", Instant.now())).isInstanceOf(IllegalArgumentException.class);
        assertThat(Payment.parse(" 120.5 ")).isEqualByComparingTo("120.50");
        assertThat(Payment.reference("  B  17 ")).isEqualTo("B 17");
        assertThat(new Payment(obligation, operator, UUID.randomUUID(), CASH, "100.00", TODAY, "B-1", " ", Instant.now(), TODAY).getNote()).isNull();
    }

    @Test
    void httpRequiresCsrfAndAnOperationKeyAndRepeatsTheSamePayment() throws Exception {
        var a = organization("Udruženje A");
        var admin = context(Role.ASSOCIATION_ADMIN, a, "admin-a");
        var operator = context(Role.OPERATOR, a, "operator-a");
        String category = read(mvc.perform(post("/api/v1/membership-categories").header("X-Access-Context", admin.getId()).with(csrf()).with(login("admin-a"))
                        .contentType("application/json").content("{\"name\":\"Počasni\",\"exemptionAllowed\":true}"))
                .andExpect(status().isCreated()).andExpect(jsonPath("$.exemptionAllowed").value(true)).andReturn(), "$.id");
        mvc.perform(post("/api/v1/membership-categories").header("X-Access-Context", admin.getId()).with(csrf()).with(login("admin-a"))
                        .contentType("application/json").content("{\"name\":\"Redovni\"}"))
                .andExpect(status().isCreated()).andExpect(jsonPath("$.exemptionAllowed").value(false));
        mvc.perform(put("/api/v1/membership-categories/" + category + "/exemption").header("X-Access-Context", operator.getId()).with(csrf()).with(login("operator-a"))
                        .contentType("application/json").content("{\"version\":0,\"allowed\":false}"))
                .andExpect(status().isForbidden());
        catalog.setFee(caller("admin-a"), admin.getId(), UUID.fromString(category), new SetFee(SEASON, "100"));
        String id = approve(operator, "operator-a", person(operator, "Marko", "Šarić"), UUID.fromString(category), SEASON, SEASON.plusYears(1)).toString();
        String path = "/api/v1/obligations/" + id + "/payments";
        String payment = "{\"method\":\"CASH\",\"amount\":\"100\",\"collectedOn\":\"" + TODAY + "\",\"reference\":\"B-1\"}";
        String key = UUID.randomUUID().toString();

        mvc.perform(post(path).header("X-Access-Context", operator.getId()).header("Idempotency-Key", key).with(login("operator-a"))
                .contentType("application/json").content(payment)).andExpect(status().isForbidden());
        mvc.perform(post(path).header("X-Access-Context", operator.getId()).with(csrf()).with(login("operator-a"))
                .contentType("application/json").content(payment)).andExpect(status().isBadRequest());
        mvc.perform(post(path).header("X-Access-Context", operator.getId()).header("Idempotency-Key", "ponovo").with(csrf()).with(login("operator-a"))
                .contentType("application/json").content(payment)).andExpect(status().isBadRequest());
        mvc.perform(post(path).header("X-Access-Context", operator.getId()).header("Idempotency-Key", key).with(csrf()).with(login("operator-a"))
                .contentType("application/json").content(payment.replace("CASH", "CARD"))).andExpect(status().isBadRequest());
        mvc.perform(post(path).header("X-Access-Context", operator.getId()).header("Idempotency-Key", key).with(csrf()).with(login("operator-a"))
                        .contentType("application/json").content(payment))
                .andExpect(status().isCreated()).andExpect(jsonPath("$.obligation.state").value("SETTLED"))
                .andExpect(jsonPath("$.obligation.activeMembership").value(true))
                .andExpect(jsonPath("$.payments[0].amount").value("100.00")).andExpect(jsonPath("$.payments[0].collectedOn").value(TODAY.toString()))
                .andExpect(header().string("Cache-Control", "no-store"));
        // A repeated submission, for example after a lost response, gets the same payment back.
        var repeated = mvc.perform(post(path).header("X-Access-Context", operator.getId()).header("Idempotency-Key", key).with(csrf()).with(login("operator-a"))
                        .contentType("application/json").content(payment))
                .andExpect(status().isOk()).andExpect(jsonPath("$.payments.length()").value(1)).andReturn();
        mvc.perform(post(path).header("X-Access-Context", operator.getId()).header("Idempotency-Key", key).with(csrf()).with(login("operator-a"))
                .contentType("application/json").content(payment.replace("B-1", "B-2"))).andExpect(status().isConflict());

        mvc.perform(get("/api/v1/obligations").param("state", "SETTLED").param("search", "saric").header("X-Access-Context", operator.getId()).with(login("operator-a")))
                .andExpect(status().isOk()).andExpect(jsonPath("$.items[0].id").value(id)).andExpect(jsonPath("$.hasNext").value(false));
        mvc.perform(get("/api/v1/obligations").param("state", "PAID").header("X-Access-Context", operator.getId()).with(login("operator-a")))
                .andExpect(status().isBadRequest());
        String paymentId = read(repeated, "$.payments[0].id");
        String reversal = "/api/v1/obligations/" + id + "/payments/" + paymentId + "/reversal";
        mvc.perform(post(reversal).header("X-Access-Context", operator.getId()).with(csrf()).with(login("operator-a"))
                .contentType("application/json").content("{\"version\":0,\"reason\":\"Pogrešan unos\"}")).andExpect(status().isForbidden());
        mvc.perform(post(reversal).header("X-Access-Context", admin.getId()).with(csrf()).with(login("admin-a"))
                        .contentType("application/json").content("{\"version\":0,\"reason\":\"Pogrešan unos\"}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.obligation.state").value("UNSETTLED"))
                .andExpect(jsonPath("$.payments[0].reversedBy").value("admin-a"));
        mvc.perform(post("/api/v1/obligations/" + id + "/exemption").header("X-Access-Context", admin.getId()).with(csrf()).with(login("admin-a"))
                        .contentType("application/json").content("{\"version\":0,\"reason\":\"Počasni član\"}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.obligation.state").value("EXEMPTED")).andExpect(jsonPath("$.decidedBy").value("admin-a"));
        mvc.perform(post("/api/v1/obligations/" + id + "/closure").header("X-Access-Context", admin.getId()).with(csrf()).with(login("admin-a"))
                .contentType("application/json").content("{\"version\":1,\"reason\":\"Istupanje\"}")).andExpect(status().isConflict());
        mvc.perform(get("/api/v1/obligations/" + UUID.randomUUID()).header("X-Access-Context", admin.getId()).with(login("admin-a")))
                .andExpect(status().isNotFound());
    }

    private UUID approve(RoleAssignment staff, String subject, Person person, UUID category, LocalDate start, LocalDate end) {
        var requested = registry.request(caller(subject), staff.getId(), new Request(person.getId(), category, start, end, null));
        UUID membership = requested.membership().id();
        registry.changeStatus(caller(subject), staff.getId(), membership, new ChangeStatus(requested.membership().version(), APPROVED, null));
        return ledger.list(caller(subject), staff.getId(), "", null, membership, 0).items().get(0).id();
    }
    private static RecordPayment cash(String amount, String reference) { return new RecordPayment(CASH, amount, TODAY, reference, null); }
    private UUID category(RoleAssignment admin, String subject, String name, LocalDate validFrom, String amount, boolean exemption) {
        UUID id = catalog.create(caller(subject), admin.getId(), new CreateCategory(name, exemption)).id();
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
    private RequestPostProcessor login(String subject) { return oidcLogin().idToken(t -> t.subject(subject).claim("iss", ISSUER)); }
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
