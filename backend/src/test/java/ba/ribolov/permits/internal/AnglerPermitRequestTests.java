package ba.ribolov.permits.internal;

import ba.ribolov.access.api.OperationalAccess;
import ba.ribolov.access.api.PortalAccounts;
import ba.ribolov.access.api.Role;
import ba.ribolov.access.internal.application.AccessContextService;
import ba.ribolov.access.model.ApplicationUser;
import ba.ribolov.access.model.RoleAssignment;
import ba.ribolov.billing.api.PermitCharges.RecordPayment;
import ba.ribolov.billing.model.Payment;
import ba.ribolov.inbox.internal.AnglerInbox;
import ba.ribolov.organizations.model.Organization;
import ba.ribolov.organizations.model.OrganizationType;
import ba.ribolov.people.internal.application.PersonRegistry;
import ba.ribolov.people.internal.application.SelfRegistration;
import ba.ribolov.people.model.Person;
import ba.ribolov.people.model.PersonRegistration;
import ba.ribolov.people.model.VerificationMethod;
import ba.ribolov.permits.internal.application.AnglerPermitRequests;
import ba.ribolov.permits.internal.application.AnglerPermitRequests.Submit;
import ba.ribolov.permits.internal.application.PermitCatalog;
import ba.ribolov.permits.internal.application.PermitRequestExpiry;
import ba.ribolov.permits.internal.application.PermitRequests;
import ba.ribolov.permits.internal.domain.PermitRequest;
import ba.ribolov.permits.internal.domain.PermitRequest.Channel;
import ba.ribolov.permits.internal.domain.PermitRequest.Status;
import ba.ribolov.permits.internal.domain.ProductVersion.Duration;
import ba.ribolov.permits.internal.domain.ProductVersion.Purpose;
import ba.ribolov.waters.model.AreaJurisdiction;
import ba.ribolov.waters.model.FishingArea;
import jakarta.persistence.EntityManager;
import jakarta.persistence.EntityNotFoundException;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import org.springframework.transaction.annotation.Transactional;
import static org.assertj.core.api.Assertions.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest
@ActiveProfiles("test")
@AutoConfigureMockMvc
@Transactional
class AnglerPermitRequestTests {
    private static final String ISSUER = "https://identity.example.test";
    private static final String URL = "/api/v1/portal/permit-requests";
    private static final ZoneId ZONE = ZoneId.of("Europe/Sarajevo");
    private static final LocalDate TODAY = LocalDate.now(ZONE);
    @Autowired EntityManager em;
    @Autowired AnglerPermitRequests portal;
    @Autowired PermitRequests requests;
    @Autowired PermitRequestExpiry expiry;
    @Autowired PermitCatalog catalog;
    @Autowired PersonRegistry people;
    @Autowired SelfRegistration registration;
    @Autowired AccessContextService contexts;
    @Autowired MockMvc mvc;
    @Autowired AnglerInbox inbox;
    private Organization association;
    private RoleAssignment operator;
    private UUID daily, members, marko;

    @BeforeEach
    void fixture() {
        association = new Organization("Udruženje A", OrganizationType.ASSOCIATION, "a@example.test", null);
        em.persist(association);
        var admin = role(Role.ASSOCIATION_ADMIN, association, "admin-a");
        operator = role(Role.OPERATOR, association, "operator-a");
        var vrbas = new FishingArea("Vrbas");
        em.persist(vrbas);
        em.persist(new AreaJurisdiction(vrbas, association, TODAY.minusYears(1).atStartOfDay(ZONE).toInstant(), null, "Rješenje 1/2026"));
        em.flush();
        daily = product(admin, "Dnevna", false, vrbas);
        members = product(admin, "Za članove", true, vrbas);
        marko = angler("marko", "Marko", "Šarić");
    }

    @Test
    void anglerFollowsTheRequestOverHttp() throws Exception {
        String body = "{\"productId\":\"" + daily + "\",\"firstDay\":\"" + TODAY.plusDays(3) + "\",\"lastDay\":null}";
        mvc.perform(get(URL).header("X-Access-Context", marko)).andExpect(status().is4xxClientError());
        mvc.perform(post(URL).header("X-Access-Context", marko).with(login("marko")).contentType("application/json").content(body)).andExpect(status().isForbidden());
        mvc.perform(post(URL + "/preview").header("X-Access-Context", marko).with(csrf()).with(login("marko")).contentType("application/json").content(body))
                .andExpect(status().isOk()).andExpect(jsonPath("$.amount").value("10.00")).andExpect(jsonPath("$.identityStatus").value("UNVERIFIED"));
        String created = mvc.perform(post(URL).header("X-Access-Context", marko).with(csrf()).with(login("marko")).contentType("application/json").content(body))
                .andExpect(status().isCreated()).andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.status").value("SUBMITTED")).andExpect(jsonPath("$.submittedBy").doesNotExist())
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        String id = com.jayway.jsonpath.JsonPath.read(created, "$.id");
        int version = com.jayway.jsonpath.JsonPath.read(created, "$.version");
        mvc.perform(post(URL).header("X-Access-Context", marko).with(csrf()).with(login("marko")).contentType("application/json").content(body))
                .andExpect(status().isConflict());
        mvc.perform(get(URL).header("X-Access-Context", marko).with(login("marko"))).andExpect(status().isOk())
                .andExpect(jsonPath("$.requests[0].id").value(id)).andExpect(jsonPath("$.requests[0].contactEmail").value("a@example.test"));
        mvc.perform(get("/api/v1/permit-requests/unissued").header("X-Access-Context", operator.getId()).with(login("operator-a")))
                .andExpect(status().isOk()).andExpect(jsonPath("$").isEmpty());
        mvc.perform(get("/api/v1/permit-requests/unissued").header("X-Access-Context", marko).with(login("marko"))).andExpect(status().isForbidden());
        mvc.perform(post(URL + "/" + id + "/withdraw").header("X-Access-Context", marko).with(csrf()).with(login("marko"))
                .contentType("application/json").content("{\"version\":" + (version + 1) + "}")).andExpect(status().isConflict());
        mvc.perform(post(URL + "/" + id + "/withdraw").header("X-Access-Context", marko).with(csrf()).with(login("marko"))
                        .contentType("application/json").content("{\"version\":" + version + "}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("CANCELLED")).andExpect(jsonPath("$.withdrawable").value(false));
    }

    @Test
    void profileOwnershipAndConditionsAreChecked() {
        var visitor = role(Role.ANGLER, null, "bez-profila");
        assertThat(portal.overview(caller("bez-profila"), visitor.getId()).identityStatus()).isNull();
        assertThatThrownBy(() -> portal.create(caller("bez-profila"), visitor.getId(), submit(daily)))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("Prvo otvorite profil");
        assertThatThrownBy(() -> portal.overview(caller("operator-a"), operator.getId())).isInstanceOf(AccessDeniedException.class);
        assertThatThrownBy(() -> portal.create(caller("marko"), marko, submit(members)))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("Nemate odobreno članstvo");
        assertThatThrownBy(() -> portal.create(caller("marko"), marko, submit(UUID.randomUUID()))).isInstanceOf(EntityNotFoundException.class);
        assertThatThrownBy(() -> portal.create(caller("marko"), marko, new Submit(daily, TODAY.minusDays(1), null))).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> portal.create(caller("marko"), marko, new Submit(daily, TODAY, null, UUID.randomUUID())))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("Ponuda dozvole se promijenila");
        UUID ana = angler("ana", "Ana", "Babić");
        var sent = portal.create(caller("marko"), marko, submit(daily));
        assertThatThrownBy(() -> portal.get(caller("ana"), ana, sent.id())).isInstanceOf(EntityNotFoundException.class);
        assertThat(portal.overview(caller("ana"), ana).requests()).isEmpty();
    }

    @Test
    void staffSeeWhereTheRequestCameFromAndPossibleDuplicates() {
        var recorded = new Person("Marko", "Šarić", LocalDate.of(1990, 5, 17), "BA", null, null, TODAY);
        em.persist(recorded);
        em.persist(new PersonRegistration(recorded, operator, Instant.now()));
        em.flush();
        var sent = portal.create(caller("marko"), marko, submit(daily));
        var seen = requests.get(staff(), operator.getId(), sent.id());
        assertThat(seen.request().channel()).isEqualTo(Channel.PORTAL);
        assertThat(seen.possibleDuplicates()).hasSize(1);
    }

    @Test
    void notificationIsPrivateAndReadingItTwiceIsSafe() throws Exception {
        String url = "/api/v1/portal/notifications";
        String header = "X-Access-Context";
        var ana = angler("ana", "Ana", "Babić");
        var sent = portal.create(caller("marko"), marko, submit(daily));
        assertThat(inbox.overview(caller("marko"), marko).items()).isEmpty();
        requests.reject(staff(), operator.getId(), sent.id(), new PermitRequests.Close(sent.version(), "Nedostaje potvrda"));
        mvc.perform(get(url).with(login("marko"))).andExpect(status().isBadRequest());
        mvc.perform(get(url).with(login("marko")).header(header, ana)).andExpect(status().isForbidden());
        mvc.perform(get(url).with(login("operator-a")).header(header, operator.getId())).andExpect(status().isForbidden());
        mvc.perform(get(url).with(login("ana")).header(header, ana)).andExpect(status().isOk()).andExpect(jsonPath("$.items").isEmpty());
        String response = mvc.perform(get(url).with(login("marko")).header(header, marko)).andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "no-store")).andExpect(jsonPath("$.unread").value(1))
                .andExpect(jsonPath("$.items[0].kind").value("REQUEST_REJECTED"))
                .andExpect(jsonPath("$.items[0].targetId").value(sent.id().toString()))
                .andExpect(jsonPath("$.items[0].subject").value("Dnevna")).andExpect(jsonPath("$.items[0].read").value(false))
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        String id = com.jayway.jsonpath.JsonPath.read(response, "$.items[0].id");
        String body = "{\"ids\":[\"" + id + "\"]}";
        mvc.perform(post(url + "/read").header(header, marko).with(login("marko")).contentType("application/json").content(body))
                .andExpect(status().isForbidden());
        mvc.perform(post(url + "/read").header(header, ana).with(login("ana")).with(csrf()).contentType("application/json").content(body))
                .andExpect(status().isNotFound());
        mvc.perform(post(url + "/read").header(header, marko).with(login("marko")).with(csrf()).contentType("application/json")
                .content("{\"ids\":[]}")).andExpect(status().isBadRequest());
        for (int i = 0; i < 2; i++) {
            mvc.perform(post(url + "/read").header(header, marko).with(login("marko")).with(csrf()).contentType("application/json").content(body))
                    .andExpect(status().isOk()).andExpect(jsonPath("$.unread").value(0)).andExpect(jsonPath("$.items[0].read").value(true));
            em.flush();
            em.clear();
        }
        assertThat(inbox.overview(caller("marko"), marko).unread()).isZero();
    }

    @Test
    void expiryAppearsOnlyWhenThePermitHasEnded() {
        var sent = portal.create(caller("marko"), marko, submit(daily));
        var entered = requests.get(staff(), operator.getId(), sent.id()).request();
        var person = people.get(staff(), operator.getId(), entered.person().id()).person();
        people.verifyIdentity(staff(), operator.getId(), person.id(), new PersonRegistry.Verify(person.version(), VerificationMethod.ID_CARD, null));
        requests.approve(staff(), operator.getId(), sent.id(), new PermitRequests.Confirm(entered.version()));
        requests.pay(staff(), operator.getId(), sent.id(), UUID.randomUUID(),
                new RecordPayment(Payment.Method.BANK_TRANSFER, "10", TODAY, "U-1", null));
        var permit = requests.issue(staff(), operator.getId(), sent.id()).permit();
        var before = inbox.overview(caller("marko"), marko);
        assertThat(before.items()).extracting(AnglerInbox.Item::kind).containsExactlyInAnyOrder(
                AnglerInbox.Kind.REQUEST_APPROVED, AnglerInbox.Kind.PERMIT_PAID, AnglerInbox.Kind.PERMIT_ISSUED);
        em.createNativeQuery("update permits.permit set ends_at = :past where id = :id")
                .setParameter("past", Instant.now()).setParameter("id", permit.id()).executeUpdate();
        em.clear();
        var after = inbox.read(caller("marko"), marko, before.items().stream().map(AnglerInbox.Item::id).toList());
        assertThat(after.unread()).isOne();
        assertThat(after.items()).filteredOn(item -> !item.read()).singleElement().satisfies(item -> {
            assertThat(item.kind()).isEqualTo(AnglerInbox.Kind.PERMIT_EXPIRED);
            assertThat(item.targetId()).isEqualTo(permit.id());
        });
    }

    @Test
    void unpaidRequestExpiresAfterItsTerm() {
        var sent = portal.create(caller("marko"), marko, submit(daily));
        var entered = requests.get(staff(), operator.getId(), sent.id()).request();
        var person = people.get(staff(), operator.getId(), entered.person().id()).person();
        people.verifyIdentity(staff(), operator.getId(), person.id(), new PersonRegistry.Verify(person.version(), VerificationMethod.ID_CARD, null));
        association.updatePaymentInstructions("Račun 555-1");
        requests.approve(staff(), operator.getId(), sent.id(), new PermitRequests.Confirm(entered.version()));
        assertThat(portal.get(caller("marko"), marko, sent.id()).paymentInstructions()).isEqualTo("Račun 555-1");
        assertThat(expiry.expireNext()).isFalse();
        em.flush();
        em.createNativeQuery("update permits.permit_request set payment_due_at = :past where id = :id")
                .setParameter("past", Instant.now().minusSeconds(60)).setParameter("id", sent.id()).executeUpdate();
        em.clear();
        assertThat(expiry.expireNext()).isTrue();
        assertThat(expiry.expireNext()).isFalse();
        assertThat(em.find(PermitRequest.class, sent.id()).getStatus()).isEqualTo(Status.EXPIRED);
        assertThat(inbox.overview(caller("marko"), marko).items()).extracting(AnglerInbox.Item::kind)
                .containsExactlyInAnyOrder(AnglerInbox.Kind.REQUEST_APPROVED, AnglerInbox.Kind.REQUEST_EXPIRED);
        assertThat(portal.get(caller("marko"), marko, sent.id()).paymentInstructions()).isNull();
        assertThat(portal.create(caller("marko"), marko, submit(daily)).status()).isEqualTo(Status.SUBMITTED);
    }

    private Submit submit(UUID product) { return new Submit(product, TODAY.plusDays(3), null); }
    private UUID angler(String subject, String firstName, String lastName) {
        registration.open(caller(subject), new SelfRegistration.Open(firstName, lastName, LocalDate.of(1990, 5, 17), "BA", null));
        em.flush();
        return contexts.available(ISSUER, subject).get(0).id();
    }
    private UUID product(RoleAssignment admin, String name, boolean membershipRequired, FishingArea area) {
        var caller = new OperationalAccess.Caller(ISSUER, "admin-a");
        var created = catalog.create(caller, admin.getId(), new PermitCatalog.Draft(null, name, Purpose.STANDARD, membershipRequired, "10", null,
                Duration.DAY, null, TODAY, null, null, List.of(area.getId())));
        catalog.publish(caller, admin.getId(), created.id(), new PermitCatalog.Confirm(created.versions().get(0).version()));
        return created.id();
    }
    private RoleAssignment role(Role role, Organization organization, String subject) {
        var user = new ApplicationUser(ISSUER, subject);
        user.updateProfile(subject, true);
        em.persist(user);
        var grant = new RoleAssignment(user, role, organization, Instant.now().minusSeconds(60), null);
        em.persist(grant); em.flush(); return grant;
    }
    private OperationalAccess.Caller staff() { return new OperationalAccess.Caller(ISSUER, "operator-a"); }
    private PortalAccounts.Caller caller(String subject) { return new PortalAccounts.Caller(ISSUER, subject, subject + "@example.test", true, subject); }
    private RequestPostProcessor login(String subject) { return oidcLogin().idToken(t -> t.subject(subject).claim("iss", ISSUER)); }
}
