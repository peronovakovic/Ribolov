package ba.ribolov.permits.internal;

import ba.ribolov.access.api.OperationalAccess;
import ba.ribolov.access.api.Role;
import ba.ribolov.access.model.ApplicationUser;
import ba.ribolov.access.model.RoleAssignment;
import ba.ribolov.billing.api.PermitCharges.RecordPayment;
import ba.ribolov.billing.internal.application.FeeLedger;
import ba.ribolov.billing.model.Obligation;
import ba.ribolov.billing.model.Obligation.State;
import ba.ribolov.membership.internal.application.MembershipCatalog;
import ba.ribolov.membership.internal.application.MembershipCatalog.CreateCategory;
import ba.ribolov.membership.internal.application.MembershipCatalog.SetFee;
import ba.ribolov.membership.internal.application.MembershipRegistry;
import ba.ribolov.membership.internal.application.MembershipRegistry.ChangeStatus;
import ba.ribolov.membership.internal.application.MembershipRegistry.Request;
import ba.ribolov.organizations.model.Organization;
import ba.ribolov.organizations.model.OrganizationType;
import ba.ribolov.people.model.IdentityVerification;
import ba.ribolov.people.model.Person;
import ba.ribolov.people.model.PersonRegistration;
import ba.ribolov.people.model.VerificationMethod;
import ba.ribolov.permits.internal.application.PermitCatalog;
import ba.ribolov.permits.internal.application.PermitCatalog.Confirm;
import ba.ribolov.permits.internal.application.PermitCatalog.Draft;
import ba.ribolov.permits.internal.application.PermitRequests;
import ba.ribolov.permits.internal.application.PermitRequests.Close;
import ba.ribolov.permits.internal.application.PermitRequests.RequestView;
import ba.ribolov.permits.internal.application.PermitRequests.Submit;
import ba.ribolov.permits.internal.domain.PermitRequest.StartMode;
import ba.ribolov.permits.internal.domain.PermitRequest.Status;
import ba.ribolov.permits.internal.domain.ProductVersion.Duration;
import ba.ribolov.rules.internal.application.FishingBanRegister;
import ba.ribolov.waters.model.AreaJurisdiction;
import ba.ribolov.waters.model.FishingArea;
import jakarta.persistence.EntityManager;
import jakarta.persistence.EntityNotFoundException;
import jakarta.persistence.OptimisticLockException;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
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
import static ba.ribolov.billing.model.Payment.Method.CASH;
import static ba.ribolov.permits.internal.domain.ProductVersion.Duration.*;
import static ba.ribolov.permits.internal.domain.ProductVersion.Purpose.STANDARD;
import static org.assertj.core.api.Assertions.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest
@ActiveProfiles("test")
@AutoConfigureMockMvc
@Transactional
class PermitRequestTests {
    private static final String ISSUER = "https://identity.example.test";
    private static final ZoneId ZONE = ZoneId.of("Europe/Sarajevo");
    private static final LocalDate TODAY = LocalDate.now(ZONE);
    private static final DateTimeFormatter DAY_FORMAT = DateTimeFormatter.ofPattern("dd.MM.yyyy.");
    @Autowired EntityManager em;
    @Autowired PermitCatalog catalog;
    @Autowired PermitRequests requests;
    @Autowired FeeLedger ledger;
    @Autowired MembershipCatalog categories;
    @Autowired MembershipRegistry memberships;
    @Autowired FishingBanRegister bans;
    @Autowired MockMvc mvc;

    @Test
    void staffEnterApproveRecordThePaymentAndIssueThePermit() {
        var a = organization("Udruženje A");
        var admin = context(Role.ASSOCIATION_ADMIN, a, "admin-a");
        var operator = context(Role.OPERATOR, a, "operator-a");
        var vrbas = area("Vrbas", a, TODAY.minusYears(1), null);
        UUID weekly = product(admin, "Sedmodnevna", "15", null, DATE_RANGE, 7, false, TODAY, null, vrbas);
        var marko = person(operator, "Marko", "Šarić");

        // The period follows the duration of the product: no past days, a range of at most seven days.
        for (var invalid : List.of(new Submit(marko.getId(), weekly, TODAY.plusDays(2), null), new Submit(marko.getId(), weekly, TODAY.plusDays(2), TODAY.plusDays(1)),
                new Submit(marko.getId(), weekly, TODAY.plusDays(2), TODAY.plusDays(9)), new Submit(marko.getId(), weekly, TODAY.minusDays(1), TODAY.plusDays(1)),
                new Submit(marko.getId(), weekly, null, TODAY.plusDays(1)), new Submit(null, weekly, TODAY, TODAY), new Submit(marko.getId(), null, TODAY, TODAY)))
            assertThatThrownBy(() -> requests.preview(caller("operator-a"), operator.getId(), invalid)).as(String.valueOf(invalid))
                    .isInstanceOf(IllegalArgumentException.class);
        var quote = requests.preview(caller("operator-a"), operator.getId(), new Submit(marko.getId(), weekly, TODAY.plusDays(2), TODAY.plusDays(4)));
        assertThat(quote.startMode()).isEqualTo(StartMode.ON_DATE);
        assertThat(quote.lastDay()).isEqualTo(TODAY.plusDays(4));
        assertThat(quote.endsAt()).isEqualTo(midnight(TODAY.plusDays(5)));
        assertThat(quote.amount()).isEqualTo("15.00");
        assertThat(quote.product().areas()).extracting(PermitRequests.AreaView::name).containsExactly("Vrbas");

        // A person whose identity was not checked can ask, but the request is approved only after the check.
        var created = requests.create(caller("operator-a"), operator.getId(), new Submit(marko.getId(), weekly, TODAY.plusDays(2), TODAY.plusDays(4)));
        RequestView request = created.request();
        assertThat(request.status()).isEqualTo(Status.SUBMITTED);
        assertThat(request.payment()).isNull();
        assertThat(created.submittedBy()).isEqualTo("operator-a");
        assertThat(created.blockers()).singleElement().asString().contains("Identitet osobe nije provjeren");
        UUID id = request.id();
        long submitted = request.version();
        assertThatThrownBy(() -> requests.approve(caller("operator-a"), operator.getId(), id, new PermitRequests.Confirm(submitted)))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("Identitet osobe nije provjeren");
        // One open request of a product for a person and period at a time.
        assertThatThrownBy(() -> requests.create(caller("admin-a"), admin.getId(), new Submit(marko.getId(), weekly, TODAY.plusDays(4), TODAY.plusDays(6))))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("otvoren zahtjev");
        verify(operator, marko);

        assertThatThrownBy(() -> requests.approve(caller("operator-a"), operator.getId(), id, new PermitRequests.Confirm(submitted + 1)))
                .isInstanceOf(OptimisticLockException.class);
        var approved = requests.approve(caller("operator-a"), operator.getId(), id, new PermitRequests.Confirm(submitted));
        assertThat(approved.request().status()).isEqualTo(Status.APPROVED);
        assertThat(approved.request().payment()).isEqualTo(State.UNSETTLED);
        // Paid within 48 hours and before the permit starts, whichever comes first.
        assertThat(approved.request().paymentDueAt()).isEqualTo(midnight(TODAY.plusDays(2)));
        assertThat(approved.settlement().dueDate()).isEqualTo(TODAY.plusDays(1));
        assertThat(approved.approvedBy()).isEqualTo("operator-a");
        assertThat(approved.blockers()).isEmpty();
        assertThatThrownBy(() -> requests.issue(caller("operator-a"), operator.getId(), id)).isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("uplata");
        // The obligation of a permit is paid through its request, not on the membership fee screens.
        UUID obligation = em.find(ba.ribolov.permits.internal.domain.PermitRequest.class, id).getObligation().getId();
        assertThatThrownBy(() -> ledger.get(caller("admin-a"), admin.getId(), obligation)).isInstanceOf(EntityNotFoundException.class);
        assertThat(ledger.list(caller("admin-a"), admin.getId(), "", null, null, 0).items()).isEmpty();

        assertThatThrownBy(() -> requests.pay(caller("operator-a"), operator.getId(), id, UUID.randomUUID(), new RecordPayment(CASH, "10", TODAY, "D-1", null)))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("dozvole");
        UUID key = UUID.randomUUID();
        var paid = requests.pay(caller("operator-a"), operator.getId(), id, key, new RecordPayment(CASH, "15", TODAY, "D-1", null));
        assertThat(paid.repeated()).isFalse();
        assertThat(paid.details().request().payment()).isEqualTo(State.SETTLED);
        assertThat(paid.details().settlement().payments()).singleElement().satisfies(payment -> {
            assertThat(payment.amount()).isEqualTo("15.00");
            assertThat(payment.recordedBy()).isEqualTo("operator-a");
        });
        assertThat(requests.pay(caller("operator-a"), operator.getId(), id, key, new RecordPayment(CASH, "15", TODAY, "D-1", null)).repeated()).isTrue();
        assertThatThrownBy(() -> requests.cancel(caller("operator-a"), operator.getId(), id, new Close(paid.details().request().version(), "Odustao")))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("uplata");

        var issued = requests.issue(caller("operator-a"), operator.getId(), id);
        assertThat(issued.request().status()).isEqualTo(Status.ISSUED);
        assertThat(issued.blockers()).isEmpty();
        assertThat(issued.permit()).satisfies(permit -> {
            assertThat(permit.number()).matches(TODAY.getYear() + "-\\d{6}");
            assertThat(permit.holder()).isEqualTo("Marko Šarić");
            assertThat(permit.startsAt()).isEqualTo(midnight(TODAY.plusDays(2)));
            assertThat(permit.endsAt()).isEqualTo(midnight(TODAY.plusDays(5)));
            assertThat(permit.issuedBy()).isEqualTo("operator-a");
        });
        assertThat(issued.request().permitNumber()).isEqualTo(issued.permit().number());
        // Issuing again returns the same permit.
        assertThat(requests.issue(caller("admin-a"), admin.getId(), id).permit().id()).isEqualTo(issued.permit().id());

        // The next permit gets the next number; a permit of the same product that overlaps is refused.
        assertThatThrownBy(() -> requests.create(caller("operator-a"), operator.getId(), new Submit(marko.getId(), weekly, TODAY.plusDays(4), TODAY.plusDays(6))))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining(issued.permit().number());
        var next = requests.create(caller("operator-a"), operator.getId(), new Submit(marko.getId(), weekly, TODAY.plusDays(5), TODAY.plusDays(5)));
        requests.approve(caller("operator-a"), operator.getId(), next.request().id(), new PermitRequests.Confirm(next.request().version()));
        requests.pay(caller("operator-a"), operator.getId(), next.request().id(), UUID.randomUUID(), new RecordPayment(CASH, "15", TODAY, "D-2", null));
        String nextNumber = requests.issue(caller("operator-a"), operator.getId(), next.request().id()).permit().number();
        assertThat(Integer.parseInt(nextNumber.substring(5))).isEqualTo(Integer.parseInt(issued.permit().number().substring(5)) + 1);

        var listed = requests.list(caller("operator-a"), operator.getId(), "saric", Status.ISSUED, 0);
        assertThat(listed.items()).extracting(RequestView::permitNumber).containsExactlyInAnyOrder(issued.permit().number(), nextNumber);
        assertThat(listed.items()).allSatisfy(view -> assertThat(view.payment()).isEqualTo(State.SETTLED));
        assertThat(requests.list(caller("operator-a"), operator.getId(), "ana", null, 0).items()).isEmpty();
    }

    @Test
    void freePermitIsIssuedOnApprovalAndCancellingAnUnpaidRequestClosesItsObligation() {
        var a = organization("Udruženje A");
        var b = organization("Udruženje B");
        var admin = context(Role.ASSOCIATION_ADMIN, a, "admin-a");
        var operator = context(Role.OPERATOR, a, "operator-a");
        var warden = context(Role.WARDEN, a, "warden-a");
        var adminB = context(Role.ASSOCIATION_ADMIN, b, "admin-b");
        var vrbas = area("Vrbas", a, TODAY.minusYears(1), null);
        UUID free = product(admin, "Dječija", "0", "Odluka skupštine 3/2026", DAY, null, false, TODAY, null, vrbas);
        UUID daily = product(admin, "Dnevna", "20", null, DAY, null, false, TODAY, null, vrbas);
        var ana = verify(operator, person(operator, "Ana", "Marić"));

        // A permit for today starts when it is issued; a free one is issued on approval, exempted on the published basis.
        var entered = requests.create(caller("operator-a"), operator.getId(), new Submit(ana.getId(), free, TODAY, TODAY));
        assertThat(entered.request().startMode()).isEqualTo(StartMode.AT_ISSUE);
        Instant before = Instant.now().minusSeconds(1);
        var approved = requests.approve(caller("operator-a"), operator.getId(), entered.request().id(), new PermitRequests.Confirm(entered.request().version()));
        assertThat(approved.request().status()).isEqualTo(Status.ISSUED);
        assertThat(approved.request().payment()).isEqualTo(State.EXEMPTED);
        assertThat(approved.settlement().decisionReason()).isEqualTo("Odluka skupštine 3/2026");
        assertThat(approved.permit().startsAt()).isAfter(before).isBefore(midnight(TODAY.plusDays(1)));
        assertThat(approved.permit().endsAt()).isEqualTo(midnight(TODAY.plusDays(1)));
        assertThatThrownBy(() -> requests.pay(caller("operator-a"), operator.getId(), entered.request().id(), UUID.randomUUID(),
                new RecordPayment(CASH, "0", TODAY, "D-1", null))).isInstanceOf(RuntimeException.class);

        // An approved request without a payment is cancelled with its obligation; a submitted one is rejected with a reason.
        var tomorrow = requests.create(caller("operator-a"), operator.getId(), new Submit(ana.getId(), daily, TODAY.plusDays(1), null));
        var approvedDaily = requests.approve(caller("admin-a"), admin.getId(), tomorrow.request().id(), new PermitRequests.Confirm(tomorrow.request().version()));
        long version = approvedDaily.request().version();
        assertThatThrownBy(() -> requests.reject(caller("operator-a"), operator.getId(), tomorrow.request().id(), new Close(version, "Greška")))
                .isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> requests.cancel(caller("operator-a"), operator.getId(), tomorrow.request().id(), new Close(version, " ")))
                .isInstanceOf(IllegalArgumentException.class);
        var cancelled = requests.cancel(caller("operator-a"), operator.getId(), tomorrow.request().id(), new Close(version, " Odustao od ribolova "));
        assertThat(cancelled.request().status()).isEqualTo(Status.CANCELLED);
        assertThat(cancelled.request().payment()).isEqualTo(State.CLOSED);
        assertThat(cancelled.closeReason()).isEqualTo("Odustao od ribolova");
        assertThat(cancelled.closedBy()).isEqualTo("operator-a");
        assertThat(cancelled.blockers()).isEmpty();
        assertThatThrownBy(() -> requests.pay(caller("operator-a"), operator.getId(), tomorrow.request().id(), UUID.randomUUID(),
                new RecordPayment(CASH, "20", TODAY, "D-2", null))).isInstanceOf(IllegalStateException.class);

        var again = requests.create(caller("operator-a"), operator.getId(), new Submit(ana.getId(), daily, TODAY.plusDays(1), TODAY.plusDays(1)));
        var rejected = requests.reject(caller("admin-a"), admin.getId(), again.request().id(), new Close(again.request().version(), "Neispravni podaci"));
        assertThat(rejected.request().status()).isEqualTo(Status.REJECTED);
        assertThat(rejected.request().payment()).isNull();
        assertThatThrownBy(() -> requests.approve(caller("admin-a"), admin.getId(), again.request().id(), new PermitRequests.Confirm(rejected.request().version())))
                .isInstanceOf(IllegalStateException.class);
        assertThat(requests.list(caller("operator-a"), operator.getId(), "", Status.CANCELLED, 0).items()).extracting(RequestView::id)
                .containsExactly(tomorrow.request().id());

        // Another association, wardens and an unknown person see nothing.
        assertThatThrownBy(() -> requests.get(caller("admin-b"), adminB.getId(), entered.request().id())).isInstanceOf(EntityNotFoundException.class);
        assertThat(requests.list(caller("admin-b"), adminB.getId(), "", null, 0).items()).isEmpty();
        assertThatThrownBy(() -> requests.create(caller("admin-b"), adminB.getId(), new Submit(ana.getId(), daily, TODAY.plusDays(1), null)))
                .isInstanceOf(EntityNotFoundException.class);
        assertThatThrownBy(() -> requests.list(caller("warden-a"), warden.getId(), "", null, 0)).isInstanceOf(AccessDeniedException.class);
        assertThatThrownBy(() -> requests.create(caller("operator-a"), operator.getId(), new Submit(UUID.randomUUID(), daily, TODAY.plusDays(1), null)))
                .isInstanceOf(EntityNotFoundException.class);
    }

    @Test
    void membershipBansAndTheOfferDecideWhetherAPermitIsGiven() {
        var a = organization("Udruženje A");
        var admin = context(Role.ASSOCIATION_ADMIN, a, "admin-a");
        var operator = context(Role.OPERATOR, a, "operator-a");
        var vrbas = area("Vrbas", a, TODAY.minusYears(1), null);
        UUID members = product(admin, "Sedmodnevna za članove", "10", null, DATE_RANGE, 7, true, TODAY, null, vrbas);
        UUID shortOffer = product(admin, "Sedmodnevna – akcija", "12", null, DATE_RANGE, 7, false, TODAY, TODAY.plusDays(5), vrbas);
        UUID yearly = product(admin, "Godišnja", "150", null, CALENDAR_YEAR, null, false, TODAY, null, vrbas);
        var ivo = verify(operator, person(operator, "Ivo", "Kovač"));

        // A product for members needs an approved membership with the fee paid or exempted for the whole period.
        var period = new Submit(ivo.getId(), members, TODAY.plusDays(1), TODAY.plusDays(3));
        assertThatThrownBy(() -> requests.create(caller("operator-a"), operator.getId(), period))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("aktivno članstvo");
        UUID fee = membership(admin, operator, ivo, TODAY.minusDays(10), TODAY.plusDays(355));
        assertThatThrownBy(() -> requests.create(caller("operator-a"), operator.getId(), period))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("aktivno članstvo");
        ledger.record(caller("operator-a"), operator.getId(), fee, UUID.randomUUID(), new FeeLedger.RecordPayment(CASH, "50", TODAY, "C-1", null));
        var entered = requests.create(caller("operator-a"), operator.getId(), period);

        // A calendar year permit starts today when it is bought during the year, or on the next first of January.
        var thisYear = requests.preview(caller("operator-a"), operator.getId(), new Submit(ivo.getId(), yearly, TODAY, null));
        assertThat(thisYear.startMode()).isEqualTo(StartMode.AT_ISSUE);
        assertThat(thisYear.lastDay()).isEqualTo(LocalDate.of(TODAY.getYear(), 12, 31));
        var nextYear = requests.preview(caller("operator-a"), operator.getId(), new Submit(ivo.getId(), yearly, LocalDate.of(TODAY.getYear() + 1, 1, 1), null));
        assertThat(nextYear.startMode()).isEqualTo(StartMode.ON_DATE);
        assertThat(nextYear.endsAt()).isEqualTo(midnight(LocalDate.of(TODAY.getYear() + 2, 1, 1)));
        if (TODAY.plusDays(1).getYear() == TODAY.getYear())
            assertThatThrownBy(() -> requests.preview(caller("operator-a"), operator.getId(), new Submit(ivo.getId(), yearly, TODAY.plusDays(1), null)))
                    .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("Godišnja dozvola");

        // A ban published later blocks the approval and is named with its reason.
        bans.publish(caller("admin-a"), admin.getId(), new FishingBanRegister.Publish(vrbas.getId(), TODAY.plusDays(2), TODAY.plusDays(2), "Mrijest mladice"));
        assertThat(requests.get(caller("operator-a"), operator.getId(), entered.request().id()).blockers()).singleElement().asString()
                .contains("Vrbas").contains("Mrijest mladice");
        assertThatThrownBy(() -> requests.approve(caller("operator-a"), operator.getId(), entered.request().id(), new PermitRequests.Confirm(entered.request().version())))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("zabranjen");
        assertThatThrownBy(() -> requests.preview(caller("operator-a"), operator.getId(), new Submit(ivo.getId(), shortOffer, TODAY.plusDays(2), TODAY.plusDays(2))))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("zabranjen");
        assertThat(requests.preview(caller("operator-a"), operator.getId(), new Submit(ivo.getId(), shortOffer, TODAY.plusDays(3), TODAY.plusDays(4))).amount())
                .isEqualTo("12.00");

        // A permit ends no later than the offer of its version.
        assertThatThrownBy(() -> requests.preview(caller("operator-a"), operator.getId(), new Submit(ivo.getId(), shortOffer, TODAY.plusDays(3), TODAY.plusDays(5))))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining(TODAY.plusDays(4).format(DAY_FORMAT));
        assertThatThrownBy(() -> requests.preview(caller("operator-a"), operator.getId(), new Submit(ivo.getId(), shortOffer, TODAY.plusDays(6), TODAY.plusDays(6))))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("nije u ponudi");
    }

    @Test
    void httpRequiresCsrfAndAnOperationKeyAndIssuesOnce() throws Exception {
        var a = organization("Udruženje A");
        var admin = context(Role.ASSOCIATION_ADMIN, a, "admin-a");
        var operator = context(Role.OPERATOR, a, "operator-a");
        var vrbas = area("Vrbas", a, TODAY.minusYears(1), null);
        UUID daily = product(admin, "Dnevna", "20", null, DAY, null, false, TODAY, null, vrbas);
        var marko = verify(operator, person(operator, "Marko", "Šarić"));
        String submit = "{\"personId\":\"" + marko.getId() + "\",\"productId\":\"" + daily + "\",\"firstDay\":\"" + TODAY.plusDays(1) + "\"}";

        mvc.perform(post("/api/v1/permit-requests/preview").header("X-Access-Context", operator.getId()).with(login("operator-a"))
                .contentType("application/json").content(submit)).andExpect(status().isForbidden());
        mvc.perform(post("/api/v1/permit-requests/preview").header("X-Access-Context", operator.getId()).with(csrf()).with(login("operator-a"))
                        .contentType("application/json").content(submit))
                .andExpect(status().isOk()).andExpect(jsonPath("$.amount").value("20.00")).andExpect(jsonPath("$.startMode").value("ON_DATE"))
                .andExpect(header().string("Cache-Control", "no-store"));
        mvc.perform(post("/api/v1/permit-requests").header("X-Access-Context", operator.getId()).with(csrf()).with(login("operator-a"))
                        .contentType("application/json").content(submit.replace(TODAY.plusDays(1).toString(), TODAY.minusDays(1).toString())))
                .andExpect(status().isBadRequest());
        String id = read(mvc.perform(post("/api/v1/permit-requests").header("X-Access-Context", operator.getId()).with(csrf()).with(login("operator-a"))
                        .contentType("application/json").content(submit))
                .andExpect(status().isCreated()).andExpect(jsonPath("$.request.status").value("SUBMITTED")).andReturn(), "$.request.id");
        String base = "/api/v1/permit-requests/" + id;
        mvc.perform(post(base + "/approval").header("X-Access-Context", operator.getId()).with(csrf()).with(login("operator-a"))
                .contentType("application/json").content("{\"version\":5}")).andExpect(status().isConflict());
        mvc.perform(post(base + "/approval").header("X-Access-Context", operator.getId()).with(csrf()).with(login("operator-a"))
                        .contentType("application/json").content("{\"version\":0}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.request.status").value("APPROVED")).andExpect(jsonPath("$.request.payment").value("UNSETTLED"));
        mvc.perform(post(base + "/permit").header("X-Access-Context", operator.getId()).with(csrf()).with(login("operator-a")))
                .andExpect(status().isConflict());

        String payment = "{\"method\":\"CASH\",\"amount\":\"20\",\"collectedOn\":\"" + TODAY + "\",\"reference\":\"D-1\"}";
        String key = UUID.randomUUID().toString();
        mvc.perform(post(base + "/payments").header("X-Access-Context", operator.getId()).with(csrf()).with(login("operator-a"))
                .contentType("application/json").content(payment)).andExpect(status().isBadRequest());
        mvc.perform(post(base + "/payments").header("X-Access-Context", operator.getId()).header("Idempotency-Key", key).with(csrf()).with(login("operator-a"))
                        .contentType("application/json").content(payment))
                .andExpect(status().isCreated()).andExpect(jsonPath("$.request.payment").value("SETTLED"))
                .andExpect(jsonPath("$.settlement.payments[0].amount").value("20.00"));
        mvc.perform(post(base + "/payments").header("X-Access-Context", operator.getId()).header("Idempotency-Key", key).with(csrf()).with(login("operator-a"))
                .contentType("application/json").content(payment)).andExpect(status().isOk());
        String number = read(mvc.perform(post(base + "/permit").header("X-Access-Context", operator.getId()).with(csrf()).with(login("operator-a")))
                .andExpect(status().isOk()).andExpect(jsonPath("$.request.status").value("ISSUED"))
                .andExpect(jsonPath("$.permit.holder").value("Marko Šarić")).andReturn(), "$.permit.number");
        mvc.perform(post(base + "/permit").header("X-Access-Context", admin.getId()).with(csrf()).with(login("admin-a")))
                .andExpect(status().isOk()).andExpect(jsonPath("$.permit.number").value(number));
        mvc.perform(get("/api/v1/permit-requests").param("status", "ISSUED").param("search", "saric").header("X-Access-Context", operator.getId())
                        .with(login("operator-a")))
                .andExpect(status().isOk()).andExpect(jsonPath("$.items[0].permitNumber").value(number)).andExpect(jsonPath("$.hasNext").value(false));
        mvc.perform(get("/api/v1/permit-requests").param("status", "PAID").header("X-Access-Context", operator.getId()).with(login("operator-a")))
                .andExpect(status().isBadRequest());
        mvc.perform(get("/api/v1/permit-requests/" + UUID.randomUUID()).header("X-Access-Context", operator.getId()).with(login("operator-a")))
                .andExpect(status().isNotFound());
        mvc.perform(post(base + "/cancellation").header("X-Access-Context", operator.getId()).with(csrf()).with(login("operator-a"))
                .contentType("application/json").content("{\"version\":3,\"reason\":\"Odustao\"}")).andExpect(status().isConflict());
    }

    private UUID membership(RoleAssignment admin, RoleAssignment operator, Person person, LocalDate start, LocalDate end) {
        UUID category = categories.create(caller("admin-a"), admin.getId(), new CreateCategory("Redovni", false)).id();
        categories.setFee(caller("admin-a"), admin.getId(), category, new SetFee(start, "50"));
        var requested = memberships.request(caller("operator-a"), operator.getId(), new Request(person.getId(), category, start, end, null));
        memberships.changeStatus(caller("operator-a"), operator.getId(), requested.membership().id(),
                new ChangeStatus(requested.membership().version(), ba.ribolov.membership.model.MembershipStatus.APPROVED, null));
        return ledger.list(caller("operator-a"), operator.getId(), "", null, requested.membership().id(), 0).items().get(0).id();
    }
    private UUID product(RoleAssignment admin, String name, String price, String exemptionBasis, Duration duration, Integer maxDays,
            boolean membershipRequired, LocalDate from, LocalDate until, FishingArea... areas) {
        var created = catalog.create(caller("admin-a"), admin.getId(), new Draft(null, name, STANDARD, membershipRequired, price, exemptionBasis,
                duration, maxDays, from, until, "Ribolov s obale.", java.util.Arrays.stream(areas).map(FishingArea::getId).toList()));
        catalog.publish(caller("admin-a"), admin.getId(), created.id(), new Confirm(created.versions().get(0).version()));
        return created.id();
    }
    private Person person(RoleAssignment staff, String firstName, String lastName) {
        var person = new Person(firstName, lastName, LocalDate.of(1990, 5, 17), "BA", null, null, TODAY);
        em.persist(person);
        em.persist(new PersonRegistration(person, staff, Instant.now()));
        em.flush();
        return person;
    }
    private Person verify(RoleAssignment staff, Person person) {
        em.persist(new IdentityVerification(person, staff, VerificationMethod.ID_CARD, null, Instant.now()));
        em.flush();
        return person;
    }
    private FishingArea area(String name, Organization organization, LocalDate from, LocalDate until) {
        var area = new FishingArea(name);
        em.persist(area);
        em.persist(new AreaJurisdiction(area, organization, midnight(from), until == null ? null : midnight(until), "Rješenje 1/2026"));
        em.flush();
        return area;
    }
    private static Instant midnight(LocalDate day) { return day.atStartOfDay(ZONE).toInstant(); }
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
