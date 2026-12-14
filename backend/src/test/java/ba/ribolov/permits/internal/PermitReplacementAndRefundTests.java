package ba.ribolov.permits.internal;

import ba.ribolov.access.api.OperationalAccess;
import ba.ribolov.access.api.Role;
import ba.ribolov.access.model.ApplicationUser;
import ba.ribolov.access.model.RoleAssignment;
import ba.ribolov.billing.api.PermitCharges.RecordPayment;
import ba.ribolov.billing.model.Obligation;
import ba.ribolov.billing.model.Refund;
import ba.ribolov.organizations.model.Organization;
import ba.ribolov.organizations.model.OrganizationType;
import ba.ribolov.people.model.IdentityVerification;
import ba.ribolov.people.model.Person;
import ba.ribolov.people.model.PersonRegistration;
import ba.ribolov.people.model.VerificationMethod;
import ba.ribolov.permits.internal.application.IssuedPermits;
import ba.ribolov.permits.internal.application.IssuedPermits.Replace;
import ba.ribolov.permits.internal.application.IssuedPermits.Verdict;
import ba.ribolov.permits.internal.application.PermitCatalog;
import ba.ribolov.permits.internal.application.PermitCatalog.Confirm;
import ba.ribolov.permits.internal.application.PermitCatalog.Draft;
import ba.ribolov.permits.internal.application.PermitRefunds;
import ba.ribolov.permits.internal.application.PermitRefunds.Approve;
import ba.ribolov.permits.internal.application.PermitRefunds.Ask;
import ba.ribolov.permits.internal.application.PermitRefunds.Payout;
import ba.ribolov.permits.internal.application.PermitRefunds.Reject;
import ba.ribolov.permits.internal.application.PermitRequests;
import ba.ribolov.permits.internal.application.PermitRequests.Submit;
import ba.ribolov.permits.internal.domain.Permit.State;
import ba.ribolov.permits.internal.domain.PermitRequest.Status;
import ba.ribolov.permits.internal.domain.ProductVersion.Duration;
import ba.ribolov.waters.model.AreaJurisdiction;
import ba.ribolov.waters.model.FishingArea;
import jakarta.persistence.EntityManager;
import jakarta.persistence.EntityNotFoundException;
import jakarta.persistence.OptimisticLockException;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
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
class PermitReplacementAndRefundTests {
    private static final String ISSUER = "https://identity.example.test";
    private static final ZoneId ZONE = ZoneId.of("Europe/Sarajevo");
    private static final LocalDate TODAY = LocalDate.now(ZONE);
    @Autowired EntityManager em;
    @Autowired PermitCatalog catalog;
    @Autowired PermitRequests requests;
    @Autowired IssuedPermits permits;
    @Autowired PermitRefunds refunds;
    @Autowired MockMvc mvc;

    @Test
    void administratorReplacesAPermitUnderTheCorrectedNameOnTheSamePayment() {
        var a = organization("Udruženje A");
        var b = organization("Udruženje B");
        var admin = context(Role.ASSOCIATION_ADMIN, a, "admin-a");
        var operator = context(Role.OPERATOR, a, "operator-a");
        var adminB = context(Role.ASSOCIATION_ADMIN, b, "admin-b");
        var vrbas = area("Vrbas", a);
        UUID daily = product(admin, "Dnevna", "20", DAY, null, vrbas);
        UUID weekly = product(admin, "Sedmodnevna", "15", DATE_RANGE, 7, vrbas);
        var marko = verify(operator, person(operator, "Marko", "Šarić"));
        var today = issue(operator, marko, daily, TODAY, null, "D-1");
        var later = issue(operator, marko, weekly, TODAY.plusDays(2), TODAY.plusDays(3), "D-2");

        // Only the administrator of the issuer replaces, and only to carry a corrected name onto the permit.
        assertThatThrownBy(() -> permits.replace(caller("operator-a"), operator.getId(), today.id(), new Replace("Ispravka imena")))
                .isInstanceOf(AccessDeniedException.class);
        assertThatThrownBy(() -> permits.replace(caller("admin-b"), adminB.getId(), today.id(), new Replace("Ispravka imena")))
                .isInstanceOf(EntityNotFoundException.class);
        assertThatThrownBy(() -> permits.replace(caller("admin-a"), admin.getId(), today.id(), new Replace("Ispravka imena")))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("isti kao na dozvoli");
        // OSO-09: the corrected name needs a new identity check before it goes onto a permit.
        marko.updateIdentity("Mirko", "Šarić", marko.getBirthDate(), TODAY);
        em.flush();
        assertThatThrownBy(() -> permits.replace(caller("admin-a"), admin.getId(), today.id(), new Replace("Ispravka imena")))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("Identitet osobe nije provjeren");
        verify(operator, marko);
        assertThatThrownBy(() -> permits.replace(caller("admin-a"), admin.getId(), today.id(), new Replace(" ")))
                .isInstanceOf(IllegalArgumentException.class);

        // KP-17: the permit is revoked and a new one issued on the same request and payment, under the corrected name.
        var replacement = permits.replace(caller("admin-a"), admin.getId(), today.id(), new Replace(" Ispravka imena "));
        assertThat(replacement.permit().holder()).isEqualTo("Mirko Šarić");
        assertThat(replacement.permit().state()).isEqualTo(State.VALID);
        assertThat(replacement.permit().number()).isNotEqualTo(today.number());
        assertThat(replacement.permit().startsAt()).isEqualTo(replacement.permit().issuedAt());
        assertThat(replacement.permit().endsAt()).isEqualTo(today.endsAt());
        assertThat(replacement.permit().amount()).isEqualTo("20.00");
        assertThat(replacement.requestId()).isEqualTo(today.requestId());
        assertThat(replacement.replaces().number()).isEqualTo(today.number());
        assertThat(replacement.replacedBy()).isNull();
        var replaced = permits.get(caller("operator-a"), operator.getId(), today.id());
        assertThat(replaced.permit().state()).isEqualTo(State.REVOKED);
        assertThat(replaced.permit().revokedAt()).isEqualTo(replacement.permit().issuedAt());
        assertThat(replaced.revocationReason()).isEqualTo("Ispravka imena");
        assertThat(replaced.replacedBy().number()).isEqualTo(replacement.permit().number());
        assertThat(replaced.permit().holder()).isEqualTo("Marko Šarić");

        // No second payment and no second document in force: the request keeps both permits on one settled obligation.
        var request = requests.get(caller("operator-a"), operator.getId(), today.requestId());
        assertThat(request.request().status()).isEqualTo(Status.ISSUED);
        assertThat(request.request().permitNumber()).isEqualTo(replacement.permit().number());
        assertThat(request.request().permitRevoked()).isFalse();
        assertThat(request.request().payment()).isEqualTo(Obligation.State.SETTLED);
        assertThat(request.permit().holder()).isEqualTo("Mirko Šarić");
        assertThat(request.earlierPermits()).singleElement().satisfies(earlier -> {
            assertThat(earlier.number()).isEqualTo(today.number());
            assertThat(earlier.revocationReason()).isEqualTo("Ispravka imena");
        });
        assertThat(request.settlement().payments()).hasSize(1);
        assertThat(permits.list(caller("operator-a"), operator.getId(), "", State.VALID, 0).items())
                .extracting(IssuedPermits.PermitView::number).containsExactly(replacement.permit().number());

        // The check of the old number names the new one; the new one is valid.
        var old = permits.check(caller("operator-a"), operator.getId(), today.number(), vrbas.getId(), null);
        assertThat(old.verdict()).isEqualTo(Verdict.REVOKED);
        assertThat(old.message()).endsWith("Razlog: Ispravka imena. Zamijenjena je dozvolom " + replacement.permit().number() + ".");
        assertThat(permits.check(caller("operator-a"), operator.getId(), replacement.permit().number(), vrbas.getId(), null).verdict())
                .isEqualTo(Verdict.VALID);
        assertThatThrownBy(() -> permits.replace(caller("admin-a"), admin.getId(), today.id(), new Replace("Opet")))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("već opozvana");

        // A permit that has not started keeps its start, so the replacement is valid exactly when the original would have been.
        var upcoming = permits.replace(caller("admin-a"), admin.getId(), later.id(), new Replace("Ispravka imena"));
        assertThat(upcoming.permit().startsAt()).isEqualTo(later.startsAt());
        assertThat(upcoming.permit().state()).isEqualTo(State.UPCOMING);
        assertThat(upcoming.permit().holder()).isEqualTo("Mirko Šarić");
    }

    @Test
    void refundOfAnIssuedPermitRevokesItAndClosesTheObligation() {
        var a = organization("Udruženje A");
        var admin = context(Role.ASSOCIATION_ADMIN, a, "admin-a");
        var operator = context(Role.OPERATOR, a, "operator-a");
        var vrbas = area("Vrbas", a);
        UUID daily = product(admin, "Dnevna", "20", DAY, null, vrbas);
        var marko = verify(operator, person(operator, "Marko", "Šarić"));
        var issued = issue(operator, marko, daily, TODAY, null, "D-1");
        long version = requests.get(caller("admin-a"), admin.getId(), issued.requestId()).request().version();

        // ODL-14: the administrator asks for the money back; the permit stays valid until the refund is approved.
        assertThatThrownBy(() -> refunds.ask(caller("operator-a"), operator.getId(), issued.requestId(), new Ask(version, "Odustao")))
                .isInstanceOf(AccessDeniedException.class);
        assertThatThrownBy(() -> refunds.ask(caller("admin-a"), admin.getId(), issued.requestId(), new Ask(version - 1, "Odustao")))
                .isInstanceOf(OptimisticLockException.class);
        assertThatThrownBy(() -> refunds.ask(caller("admin-a"), admin.getId(), issued.requestId(), new Ask(version, " ")))
                .isInstanceOf(IllegalArgumentException.class);
        var asked = refunds.ask(caller("admin-a"), admin.getId(), issued.requestId(), new Ask(version, " Ribolovac odustao "));
        var refund = asked.settlement().refunds().get(0);
        assertThat(refund.status()).isEqualTo(Refund.Status.REQUESTED);
        assertThat(refund.amount()).isEqualTo("20.00");
        assertThat(refund.reason()).isEqualTo("Ribolovac odustao");
        assertThat(refund.requestedBy()).isEqualTo("admin-a");
        assertThat(refund.paymentId()).isEqualTo(asked.settlement().payments().get(0).id());
        assertThat(asked.request().refund()).isEqualTo(Refund.Status.REQUESTED);
        assertThat(asked.permit().revokedAt()).isNull();
        // KP-18: the same payment is not asked back twice, and a permit whose money is being returned is not replaced.
        assertThatThrownBy(() -> refunds.ask(caller("admin-a"), admin.getId(), issued.requestId(), new Ask(version, "Opet")))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("već zatražen");
        assertThatThrownBy(() -> permits.replace(caller("admin-a"), admin.getId(), issued.id(), new Replace("Ispravka")))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("povrat");
        assertThatThrownBy(() -> refunds.execute(caller("admin-a"), admin.getId(), issued.requestId(), refund.id(), new Payout(refund.version(), CASH, TODAY, "I-1")))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("odobren povrat");
        assertThatThrownBy(() -> refunds.approve(caller("admin-a"), admin.getId(), issued.requestId(), refund.id(), new Approve(refund.version() + 1)))
                .isInstanceOf(OptimisticLockException.class);
        assertThatThrownBy(() -> refunds.approve(caller("admin-a"), admin.getId(), issued.requestId(), UUID.randomUUID(), new Approve(0L)))
                .isInstanceOf(EntityNotFoundException.class);

        // Approval revokes the permit in force with the reason of the refund.
        var approved = refunds.approve(caller("admin-a"), admin.getId(), issued.requestId(), refund.id(), new Approve(refund.version()));
        var decided = approved.settlement().refunds().get(0);
        assertThat(decided.status()).isEqualTo(Refund.Status.APPROVED);
        assertThat(decided.decidedBy()).isEqualTo("admin-a");
        assertThat(approved.permit().revokedAt()).isNotNull();
        assertThat(approved.permit().revocationReason()).isEqualTo("Ribolovac odustao");
        assertThat(approved.request().permitRevoked()).isTrue();
        assertThat(permits.check(caller("operator-a"), operator.getId(), issued.number(), vrbas.getId(), null).verdict()).isEqualTo(Verdict.REVOKED);

        // The payout is recorded no later than today and not before the money was collected; the obligation then closes.
        assertThatThrownBy(() -> refunds.execute(caller("admin-a"), admin.getId(), issued.requestId(), refund.id(),
                new Payout(decided.version(), CASH, TODAY.plusDays(1), "I-1"))).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> refunds.execute(caller("admin-a"), admin.getId(), issued.requestId(), refund.id(),
                new Payout(decided.version(), CASH, TODAY.minusDays(1), "I-1"))).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> refunds.execute(caller("admin-a"), admin.getId(), issued.requestId(), refund.id(),
                new Payout(decided.version(), null, TODAY, "I-1"))).isInstanceOf(IllegalArgumentException.class);
        var executed = refunds.execute(caller("admin-a"), admin.getId(), issued.requestId(), refund.id(), new Payout(decided.version(), CASH, TODAY, " I-1 "));
        var paidOut = executed.settlement().refunds().get(0);
        assertThat(paidOut.status()).isEqualTo(Refund.Status.EXECUTED);
        assertThat(paidOut.reference()).isEqualTo("I-1");
        assertThat(paidOut.paidOn()).isEqualTo(TODAY);
        assertThat(paidOut.executedBy()).isEqualTo("admin-a");
        assertThat(executed.settlement().state()).isEqualTo(Obligation.State.CLOSED);
        assertThat(executed.settlement().decisionReason()).isEqualTo("Ribolovac odustao");
        // The payment stays as recorded: a refund is a separate record, not a reversal (UPL-06, KP-18).
        assertThat(executed.settlement().payments()).singleElement().satisfies(payment -> assertThat(payment.reversedAt()).isNull());
        assertThat(executed.request().status()).isEqualTo(Status.ISSUED);
        assertThat(executed.request().refund()).isEqualTo(Refund.Status.EXECUTED);
        assertThat(requests.list(caller("operator-a"), operator.getId(), "", Status.ISSUED, 0).items())
                .singleElement().satisfies(item -> assertThat(item.refund()).isEqualTo(Refund.Status.EXECUTED));
        long after = executed.request().version();
        assertThatThrownBy(() -> refunds.ask(caller("admin-a"), admin.getId(), issued.requestId(), new Ask(after, "Opet")))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("zatvorena");
    }

    @Test
    void paidRequestWithoutPermitIsClosedWithoutIssueAndAnEndedPermitIsNotRefunded() {
        var a = organization("Udruženje A");
        var admin = context(Role.ASSOCIATION_ADMIN, a, "admin-a");
        var operator = context(Role.OPERATOR, a, "operator-a");
        var vrbas = area("Vrbas", a);
        UUID daily = product(admin, "Dnevna", "20", DAY, null, vrbas);
        var ana = verify(operator, person(operator, "Ana", "Marić"));
        UUID paid = paidRequest(operator, ana, daily, TODAY.plusDays(1), "D-1");
        long version = requests.get(caller("admin-a"), admin.getId(), paid).request().version();

        // A refund being asked holds the payment: the permit is not issued while it lasts.
        var asked = refunds.ask(caller("admin-a"), admin.getId(), paid, new Ask(version, "Pogrešan dan"));
        assertThat(asked.blockers()).contains("Za uplatu je zatražen ili izvršen povrat, pa se dozvola ne izdaje.");
        assertThatThrownBy(() -> requests.issue(caller("operator-a"), operator.getId(), paid))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("povrat");
        var first = asked.settlement().refunds().get(0);
        assertThatThrownBy(() -> refunds.reject(caller("admin-a"), admin.getId(), paid, first.id(), new Reject(first.version(), " ")))
                .isInstanceOf(IllegalArgumentException.class);
        var rejected = refunds.reject(caller("admin-a"), admin.getId(), paid, first.id(), new Reject(first.version(), "Nije dokazano"));
        assertThat(rejected.settlement().refunds().get(0).status()).isEqualTo(Refund.Status.REJECTED);
        assertThat(rejected.settlement().refunds().get(0).rejectionReason()).isEqualTo("Nije dokazano");
        assertThat(rejected.blockers()).isEmpty();
        assertThatThrownBy(() -> refunds.approve(caller("admin-a"), admin.getId(), paid, first.id(), new Approve(first.version() + 1)))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("zatražen povrat");

        // After a rejection the payment may be asked back again; with no permit, approval revokes nothing.
        var again = refunds.ask(caller("admin-a"), admin.getId(), paid, new Ask(rejected.request().version(), "Ribolovac odustao"));
        var second = again.settlement().refunds().get(1);
        var approved = refunds.approve(caller("admin-a"), admin.getId(), paid, second.id(), new Approve(second.version()));
        assertThat(approved.permit()).isNull();
        var decided = approved.settlement().refunds().get(1);
        var closed = refunds.execute(caller("admin-a"), admin.getId(), paid, second.id(), new Payout(decided.version(), BANK_TRANSFER, TODAY, "T-1"));
        // DOZ-05 and KP-44: the request ends as closed without issue and owes nothing.
        assertThat(closed.request().status()).isEqualTo(Status.CLOSED_WITHOUT_ISSUE);
        assertThat(closed.closeReason()).isEqualTo("Ribolovac odustao");
        assertThat(closed.closedBy()).isEqualTo("admin-a");
        assertThat(closed.request().payment()).isEqualTo(Obligation.State.CLOSED);
        assertThat(closed.blockers()).isEmpty();
        assertThatThrownBy(() -> requests.issue(caller("operator-a"), operator.getId(), paid)).isInstanceOf(IllegalStateException.class);
        assertThat(requests.list(caller("operator-a"), operator.getId(), "", Status.CLOSED_WITHOUT_ISSUE, 0).items())
                .extracting(PermitRequests.RequestView::id).containsExactly(paid);

        // The closed request no longer holds the day, and the reference of a payout is not used twice.
        UUID other = paidRequest(operator, ana, daily, TODAY.plusDays(1), "D-2");
        var otherAsked = refunds.ask(caller("admin-a"), admin.getId(), other,
                new Ask(requests.get(caller("admin-a"), admin.getId(), other).request().version(), "Dvostruka uplata"));
        var otherRefund = otherAsked.settlement().refunds().get(0);
        var otherApproved = refunds.approve(caller("admin-a"), admin.getId(), other, otherRefund.id(), new Approve(otherRefund.version()));
        long otherVersion = otherApproved.settlement().refunds().get(0).version();
        assertThatThrownBy(() -> refunds.execute(caller("admin-a"), admin.getId(), other, otherRefund.id(), new Payout(otherVersion, BANK_TRANSFER, TODAY, "t-1")))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("referencom");

        // ODL-14: an ended permit is not revoked, so its payment is not refunded.
        var marko = verify(operator, person(operator, "Marko", "Šarić"));
        var ended = issue(operator, marko, daily, TODAY.plusDays(3), null, "D-3");
        em.createNativeQuery("update permits.permit set starts_at = ?, ends_at = ?, issued_at = ? where id = ?")
                .setParameter(1, midnight(TODAY.minusDays(3))).setParameter(2, midnight(TODAY.minusDays(2)))
                .setParameter(3, midnight(TODAY.minusDays(4))).setParameter(4, ended.id()).executeUpdate();
        em.clear();
        long endedVersion = requests.get(caller("admin-a"), admin.getId(), ended.requestId()).request().version();
        assertThatThrownBy(() -> refunds.ask(caller("admin-a"), admin.getId(), ended.requestId(), new Ask(endedVersion, "Kasno")))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("istekla");
    }

    @Test
    void httpReplacesAndRefundsWithCsrfForTheAdministratorOnly() throws Exception {
        var a = organization("Udruženje A");
        var admin = context(Role.ASSOCIATION_ADMIN, a, "admin-a");
        var operator = context(Role.OPERATOR, a, "operator-a");
        var vrbas = area("Vrbas", a);
        UUID daily = product(admin, "Dnevna", "20", DAY, null, vrbas);
        var marko = verify(operator, person(operator, "Marko", "Šarić"));
        var issued = issue(operator, marko, daily, TODAY.plusDays(1), null, "D-1");
        marko.updateIdentity("Mirko", "Šarić", marko.getBirthDate(), TODAY);
        verify(operator, marko);

        String replacement = "/api/v1/permits/" + issued.id() + "/replacement";
        mvc.perform(post(replacement).header("X-Access-Context", admin.getId()).with(login("admin-a"))
                .contentType("application/json").content("{\"reason\":\"Ispravka imena\"}")).andExpect(status().isForbidden());
        mvc.perform(post(replacement).header("X-Access-Context", operator.getId()).with(csrf()).with(login("operator-a"))
                .contentType("application/json").content("{\"reason\":\"Ispravka imena\"}")).andExpect(status().isForbidden());
        mvc.perform(post(replacement).header("X-Access-Context", admin.getId()).with(csrf()).with(login("admin-a"))
                .contentType("application/json").content("{\"reason\":\"\"}")).andExpect(status().isBadRequest());
        String newId = read(mvc.perform(post(replacement).header("X-Access-Context", admin.getId()).with(csrf()).with(login("admin-a"))
                        .contentType("application/json").content("{\"reason\":\"Ispravka imena\"}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.permit.holder").value("Mirko Šarić"))
                .andExpect(jsonPath("$.replaces.number").value(issued.number())).andExpect(header().string("Cache-Control", "no-store"))
                .andReturn(), "$.permit.id");
        mvc.perform(post(replacement).header("X-Access-Context", admin.getId()).with(csrf()).with(login("admin-a"))
                .contentType("application/json").content("{\"reason\":\"Opet\"}")).andExpect(status().isConflict());
        mvc.perform(get("/api/v1/permits/" + issued.id()).header("X-Access-Context", operator.getId()).with(login("operator-a")))
                .andExpect(status().isOk()).andExpect(jsonPath("$.replacedBy.id").value(newId));

        String base = "/api/v1/permit-requests/" + issued.requestId();
        int version = Integer.parseInt(read(mvc.perform(get(base).header("X-Access-Context", operator.getId()).with(login("operator-a")))
                .andExpect(status().isOk()).andExpect(jsonPath("$.earlierPermits[0].number").value(issued.number()))
                .andReturn(), "$.request.version").toString());
        mvc.perform(post(base + "/refunds").header("X-Access-Context", operator.getId()).with(csrf()).with(login("operator-a"))
                .contentType("application/json").content("{\"version\":" + version + ",\"reason\":\"Odustao\"}")).andExpect(status().isForbidden());
        mvc.perform(post(base + "/refunds").header("X-Access-Context", admin.getId()).with(login("admin-a"))
                .contentType("application/json").content("{\"version\":" + version + ",\"reason\":\"Odustao\"}")).andExpect(status().isForbidden());
        var asked = mvc.perform(post(base + "/refunds").header("X-Access-Context", admin.getId()).with(csrf()).with(login("admin-a"))
                        .contentType("application/json").content("{\"version\":" + version + ",\"reason\":\"Odustao\"}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.request.refund").value("REQUESTED"))
                .andExpect(jsonPath("$.settlement.refunds[0].amount").value("20.00")).andReturn();
        String refundId = read(asked, "$.settlement.refunds[0].id");
        mvc.perform(post(base + "/refunds").header("X-Access-Context", admin.getId()).with(csrf()).with(login("admin-a"))
                .contentType("application/json").content("{\"version\":" + version + ",\"reason\":\"Odustao\"}")).andExpect(status().isConflict());
        mvc.perform(post(base + "/refunds/" + UUID.randomUUID() + "/approval").header("X-Access-Context", admin.getId()).with(csrf()).with(login("admin-a"))
                .contentType("application/json").content("{\"version\":0}")).andExpect(status().isNotFound());
        mvc.perform(post(base + "/refunds/" + refundId + "/approval").header("X-Access-Context", admin.getId()).with(csrf()).with(login("admin-a"))
                .contentType("application/json").content("{\"version\":0}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.settlement.refunds[0].status").value("APPROVED"))
                .andExpect(jsonPath("$.permit.revocationReason").value("Odustao"));
        mvc.perform(post(base + "/refunds/" + refundId + "/approval").header("X-Access-Context", admin.getId()).with(csrf()).with(login("admin-a"))
                .contentType("application/json").content("{\"version\":0}")).andExpect(status().isConflict());
        String payout = "{\"version\":1,\"method\":\"BANK_TRANSFER\",\"paidOn\":\"" + TODAY + "\",\"reference\":\"T-1\"}";
        mvc.perform(post(base + "/refunds/" + refundId + "/execution").header("X-Access-Context", admin.getId()).with(csrf()).with(login("admin-a"))
                .contentType("application/json").content("{\"version\":1,\"method\":\"BANK_TRANSFER\",\"paidOn\":\"sutra\",\"reference\":\"T-1\"}"))
                .andExpect(status().isBadRequest());
        mvc.perform(post(base + "/refunds/" + refundId + "/execution").header("X-Access-Context", admin.getId()).with(csrf()).with(login("admin-a"))
                        .contentType("application/json").content(payout))
                .andExpect(status().isOk()).andExpect(jsonPath("$.settlement.refunds[0].status").value("EXECUTED"))
                .andExpect(jsonPath("$.settlement.state").value("CLOSED")).andExpect(jsonPath("$.request.status").value("ISSUED"))
                .andExpect(header().string("Cache-Control", "no-store"));
    }

    /** The permit of a paid request; {@code lastDay} only for a range of days. */
    private record Issued(UUID id, UUID requestId, String number, Instant startsAt, Instant endsAt) {}
    private Issued issue(RoleAssignment operator, Person person, UUID product, LocalDate firstDay, LocalDate lastDay, String receipt) {
        UUID id = paidRequest(operator, person, product, firstDay, lastDay, receipt);
        var permit = requests.issue(caller("operator-a"), operator.getId(), id).permit();
        return new Issued(permit.id(), id, permit.number(), permit.startsAt(), permit.endsAt());
    }
    private UUID paidRequest(RoleAssignment operator, Person person, UUID product, LocalDate firstDay, String receipt) {
        return paidRequest(operator, person, product, firstDay, null, receipt);
    }
    private UUID paidRequest(RoleAssignment operator, Person person, UUID product, LocalDate firstDay, LocalDate lastDay, String receipt) {
        var entered = requests.create(caller("operator-a"), operator.getId(), new Submit(person.getId(), product, firstDay, lastDay));
        UUID id = entered.request().id();
        requests.approve(caller("operator-a"), operator.getId(), id, new PermitRequests.Confirm(entered.request().version()));
        requests.pay(caller("operator-a"), operator.getId(), id, UUID.randomUUID(), new RecordPayment(CASH, entered.request().amount(), TODAY, receipt, null));
        return id;
    }
    private UUID product(RoleAssignment admin, String name, String price, Duration duration, Integer maxDays, FishingArea... areas) {
        var created = catalog.create(caller("admin-a"), admin.getId(), new Draft(null, name, STANDARD, false, price, null,
                duration, maxDays, TODAY, null, "Ribolov s obale.", java.util.Arrays.stream(areas).map(FishingArea::getId).toList()));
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
    private FishingArea area(String name, Organization organization) {
        var area = new FishingArea(name);
        em.persist(area);
        em.persist(new AreaJurisdiction(area, organization, midnight(TODAY.minusYears(1)), null, "Rješenje 1/2026"));
        em.flush();
        return area;
    }
    private static Instant midnight(LocalDate day) { return day.atStartOfDay(ZONE).toInstant(); }
    private <T> T read(MvcResult result, String path) throws Exception {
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
