package ba.ribolov.membership.internal;

import ba.ribolov.access.api.OperationalAccess;
import ba.ribolov.access.api.PortalAccounts;
import ba.ribolov.access.api.Role;
import ba.ribolov.access.internal.application.AccessContextService;
import ba.ribolov.access.model.ApplicationUser;
import ba.ribolov.access.model.RoleAssignment;
import ba.ribolov.billing.internal.application.AnglerMemberships;
import ba.ribolov.billing.internal.application.FeeLedger;
import ba.ribolov.billing.model.Obligation;
import ba.ribolov.billing.model.Payment;
import ba.ribolov.inbox.internal.AnglerInbox;
import ba.ribolov.membership.internal.application.AnglerMembershipRequests;
import ba.ribolov.membership.internal.application.MembershipRegistry;
import ba.ribolov.membership.model.*;
import ba.ribolov.organizations.model.Organization;
import ba.ribolov.organizations.model.OrganizationType;
import ba.ribolov.people.internal.application.SelfRegistration;
import jakarta.persistence.EntityManager;
import jakarta.persistence.EntityNotFoundException;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;

import static org.assertj.core.api.Assertions.*;
import static ba.ribolov.billing.internal.application.AnglerMemberships.CardStatus.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Transactional
class AnglerMembershipTests {
    private static final String ISSUER = "https://identity.example.test";
    private static final String URL = "/api/v1/portal/memberships";
    private static final String CONTEXT = "X-Access-Context";
    private final LocalDate today = LocalDate.now(ZoneId.of("Europe/Sarajevo"));
    private final OperationalAccess.Caller staff = new OperationalAccess.Caller(ISSUER, "operator");
    @Autowired EntityManager em;
    @Autowired MockMvc mvc;
    @Autowired SelfRegistration registration;
    @Autowired AccessContextService contexts;
    @Autowired AnglerMembershipRequests requests;
    @Autowired AnglerMemberships portal;
    @Autowired MembershipRegistry registry;
    @Autowired FeeLedger fees;
    @Autowired AnglerInbox inbox;
    private UUID role, other, admin;
    private MembershipCategory category;
    private MembershipFee price;

    @BeforeEach
    void prepare() {
        var org = new Organization("Udruženje A", OrganizationType.ASSOCIATION, "a@example.test", null);
        em.persist(org);
        var account = new ApplicationUser(ISSUER, "operator");
        account.updateProfile("Administrator", true);
        em.persist(account);
        var assignment = new RoleAssignment(account, Role.ASSOCIATION_ADMIN, org, Instant.now().minusSeconds(60), null);
        em.persist(assignment);
        admin = assignment.getId();
        category = new MembershipCategory(assignment, "Redovni", true);
        em.persist(category);
        price = new MembershipFee(category, assignment, today, "42.50", Instant.now());
        em.persist(price);
        em.flush();
        role = angler("marko");
        other = angler("ana");
    }

    @Test
    void previewAndWithdrawalArePrivateAndVersioned() throws Exception {
        var login = oidcLogin().idToken(t -> t.subject("marko").claim("iss", ISSUER));
        var body = """
                {"categoryId":"%s","year":%d,"feeId":"%s","feeVersion":%d,"note":"Privatna napomena"}
                """.formatted(category.getId(), today.getYear(), price.getId(), price.getVersion());
        mvc.perform(get(URL).with(login)).andExpect(status().isBadRequest());
        mvc.perform(get(URL).with(login).header(CONTEXT, other)).andExpect(status().isForbidden());
        mvc.perform(post(URL).with(login).header(CONTEXT, role).contentType("application/json").content(body))
                .andExpect(status().isForbidden());
        mvc.perform(post(URL + "/preview").with(login).with(csrf()).header(CONTEXT, role).contentType("application/json").content(body))
                .andExpect(status().isOk()).andExpect(jsonPath("$.amount").value("42.50"));
        assertThat(em.createQuery("select count(g) from PersonRegistration g", Long.class).getSingleResult()).isZero();
        mvc.perform(post(URL).with(login).with(csrf()).header(CONTEXT, role).contentType("application/json").content(body))
                .andExpect(status().isCreated()).andExpect(jsonPath("$.status").value("REQUESTED"));
        mvc.perform(get(URL).with(login).header(CONTEXT, role)).andExpect(status().isOk()).andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.memberships[0].category").value("Redovni")).andExpect(jsonPath("$.memberships[0].active").value(false))
                .andExpect(jsonPath("$.memberships[0].note").doesNotExist()).andExpect(jsonPath("$.memberships[0].requestedBy").doesNotExist())
                .andExpect(jsonPath("$.memberships[0].nationalId").doesNotExist());
        var item = own();
        assertThat(item.withdrawable()).isTrue();
        assertThat(portal.overview(caller("ana"), other).memberships()).isEmpty();
        assertThatThrownBy(() -> requests.withdraw(caller("ana"), other, item.id(), new AnglerMembershipRequests.Withdraw(item.version())))
                .isInstanceOf(EntityNotFoundException.class);
        assertThatThrownBy(() -> portal.overview(caller("operator"), admin)).isInstanceOf(AccessDeniedException.class);
        String withdraw = URL + "/" + item.id() + "/withdraw";
        mvc.perform(post(withdraw).with(login).with(csrf()).header(CONTEXT, role).contentType("application/json").content("{\"version\":99}"))
                .andExpect(status().isConflict());
        mvc.perform(post(withdraw).with(login).with(csrf()).header(CONTEXT, role).contentType("application/json")
                .content("{\"version\":" + item.version() + "}")).andExpect(status().isOk()).andExpect(jsonPath("$.status").value("CANCELLED"));
        assertThat(own().withdrawable()).isFalse();
        assertThat(registry.get(staff, admin, item.id()).history()).hasSize(2);
    }

    @Test
    void cardIsPrivateAndUsesOnePermanentNumberAcrossSeasons() throws Exception {
        var sent = requests.submit(caller("marko"), role, submit());
        var login = oidcLogin().idToken(t -> t.subject("marko").claim("iss", ISSUER));
        var cardUrl = URL + "/" + sent.id() + "/card";
        assertThat(own().memberNumber()).isNull();
        mvc.perform(get(cardUrl).with(login).header(CONTEXT, role)).andExpect(status().isNotFound());
        var approved = registry.changeStatus(staff, admin, sent.id(), new MembershipRegistry.ChangeStatus(
                sent.version(), MembershipStatus.APPROVED, null));
        String number = approved.memberNumber();
        assertThat(number).matches("[0-9]{8,}");
        assertThat(own().memberNumber()).isEqualTo(number);
        mvc.perform(get(cardUrl).with(login)).andExpect(status().isBadRequest());
        mvc.perform(get(cardUrl).with(login).header(CONTEXT, other)).andExpect(status().isForbidden());
        mvc.perform(get(cardUrl).with(oidcLogin().idToken(t -> t.subject("ana").claim("iss", ISSUER))).header(CONTEXT, other))
                .andExpect(status().isNotFound());
        mvc.perform(get(cardUrl).with(login).header(CONTEXT, role)).andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.holder").value("marko Test")).andExpect(jsonPath("$.memberNumber").value(number))
                .andExpect(jsonPath("$.organizationName").value("Udruženje A")).andExpect(jsonPath("$.status").value("INACTIVE"))
                .andExpect(jsonPath("$.generatedAt").exists()).andExpect(jsonPath("$.payment").doesNotExist())
                .andExpect(jsonPath("$.amount").doesNotExist()).andExpect(jsonPath("$.id").doesNotExist())
                .andExpect(jsonPath("$.birthDate").doesNotExist()).andExpect(jsonPath("$.nationalId").doesNotExist());
        var next = requests.submit(caller("marko"), role, new AnglerMembershipRequests.Submit(
                category.getId(), today.getYear() + 1, price.getId(), price.getVersion(), null));
        // A pending season cannot borrow the card of an earlier one.
        assertThatThrownBy(() -> portal.card(caller("marko"), role, next.id())).isInstanceOf(EntityNotFoundException.class);
        registry.changeStatus(staff, admin, next.id(), new MembershipRegistry.ChangeStatus(next.version(), MembershipStatus.APPROVED, null));
        var nextCard = portal.card(caller("marko"), role, next.id());
        assertThat(nextCard.memberNumber()).isEqualTo(number);
        assertThat(nextCard.status()).isEqualTo(UPCOMING);
        assertThat(nextCard.startDate()).isEqualTo(LocalDate.of(today.getYear() + 1, 1, 1));
        registry.changeStatus(staff, admin, sent.id(), new MembershipRegistry.ChangeStatus(
                approved.membership().version(), MembershipStatus.TERMINATED, "Na zahtjev člana"));
        assertThat(portal.card(caller("marko"), role, sent.id()).status()).isEqualTo(TERMINATED);
        assertThat(portal.card(caller("marko"), role, next.id()).memberNumber()).isEqualTo(number);
        assertThat(em.createQuery("select count(a) from AssociationMember a", Long.class).getSingleResult()).isEqualTo(1);
    }

    @Test
    void rejectionAppearsOnlyInTheApplicantsInbox() {
        var sent = requests.submit(caller("marko"), role, submit());
        registry.changeStatus(staff, admin, sent.id(), new MembershipRegistry.ChangeStatus(sent.version(), MembershipStatus.REJECTED, "Odluka"));
        assertThat(inbox.overview(caller("ana"), other).items()).isEmpty();
        assertThat(inbox.overview(caller("marko"), role).items()).singleElement().satisfies(item -> {
            assertThat(item.kind()).isEqualTo(AnglerInbox.Kind.MEMBERSHIP_REJECTED);
            assertThat(item.targetId()).isEqualTo(sent.id());
        });
    }

    @Test
    void approvalPaymentReversalExemptionAndSuspensionAreDistinct() {
        var sent = requests.submit(caller("marko"), role, submit());
        assertThatThrownBy(() -> requests.submit(caller("marko"), role, submit())).isInstanceOf(IllegalStateException.class);
        var approved = registry.changeStatus(staff, admin, sent.id(), new MembershipRegistry.ChangeStatus(sent.version(), MembershipStatus.APPROVED, null));
        assertThat(own().active()).isFalse();
        assertThat(own().payment()).isEqualTo(Obligation.State.UNSETTLED);
        assertThat(own().dueDate()).isEqualTo(today);
        assertThat(own().withdrawable()).isFalse();
        var fee = fees.list(staff, admin, null, null, sent.id(), 0).items().get(0);
        var paid = fees.record(staff, admin, fee.id(), UUID.randomUUID(),
                new FeeLedger.RecordPayment(Payment.Method.CASH, "42.50", today, "Z-1", null)).details().payments().get(0);
        assertThat(own().active()).isTrue();
        assertThat(own().paidOn()).isEqualTo(today);
        var items = inbox.overview(caller("marko"), role).items();
        assertThat(items).extracting(AnglerInbox.Item::kind).containsExactlyInAnyOrder(
                AnglerInbox.Kind.MEMBERSHIP_APPROVED, AnglerInbox.Kind.MEMBERSHIP_PAID);
        assertThat(inbox.read(caller("marko"), role, items.stream().map(AnglerInbox.Item::id).toList()).unread()).isZero();
        assertThat(portal.card(caller("marko"), role, sent.id()).status()).isEqualTo(ACTIVE);
        fees.reverse(staff, admin, fee.id(), paid.id(), new FeeLedger.Reverse(paid.version(), "Ispravka"));
        assertThat(own().active()).isFalse();
        assertThat(own().paidOn()).isNull();
        assertThat(inbox.overview(caller("marko"), role).items()).extracting(AnglerInbox.Item::kind)
                .containsExactly(AnglerInbox.Kind.MEMBERSHIP_APPROVED);
        assertThat(portal.card(caller("marko"), role, sent.id()).status()).isEqualTo(INACTIVE);
        fees.exempt(staff, admin, fee.id(), new FeeLedger.Decide(fees.get(staff, admin, fee.id()).obligation().version(), "Odluka"));
        assertThat(own().active()).isTrue();
        assertThat(portal.card(caller("marko"), role, sent.id()).status()).isEqualTo(ACTIVE);
        registry.changeStatus(staff, admin, sent.id(), new MembershipRegistry.ChangeStatus(approved.membership().version(), MembershipStatus.SUSPENDED, "Odluka"));
        assertThat(own().active()).isFalse();
        assertThat(own().payment()).isEqualTo(Obligation.State.EXEMPTED);
        assertThat(portal.card(caller("marko"), role, sent.id()).status()).isEqualTo(SUSPENDED);
    }

    @Test
    void anotherPriceNeedsConfirmationAndPastSeasonsCannotBeRequested() {
        var initial = submit();
        price.correct("55");
        em.flush();
        assertThatThrownBy(() -> requests.submit(caller("marko"), role, initial)).isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("promijenila");
        assertThatThrownBy(() -> requests.preview(caller("marko"), role,
                new AnglerMembershipRequests.Selection(category.getId(), today.getYear() - 1))).isInstanceOf(IllegalArgumentException.class);
        assertThat(portal.overview(caller("marko"), role).memberships()).isEmpty();
    }

    private AnglerMemberships.Item own() { return portal.overview(caller("marko"), role).memberships().get(0); }
    private AnglerMembershipRequests.Submit submit() {
        return new AnglerMembershipRequests.Submit(category.getId(), today.getYear(), price.getId(), price.getVersion(), null);
    }
    private UUID angler(String subject) {
        registration.open(caller(subject), new SelfRegistration.Open(subject, "Test", LocalDate.of(1990, 1, 1), "BA", null));
        return contexts.available(ISSUER, subject).get(0).id();
    }
    private PortalAccounts.Caller caller(String subject) {
        return new PortalAccounts.Caller(ISSUER, subject, subject + "@example.test", true, subject);
    }
}
