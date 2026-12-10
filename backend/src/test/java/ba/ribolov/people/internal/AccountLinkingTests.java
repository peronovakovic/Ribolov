package ba.ribolov.people.internal;

import ba.ribolov.access.api.AccessContextView;
import ba.ribolov.access.api.OneTimeLinks;
import ba.ribolov.access.api.OperationalAccess;
import ba.ribolov.access.api.PortalAccounts;
import ba.ribolov.access.api.Role;
import ba.ribolov.access.internal.application.AccessContextService;
import ba.ribolov.access.model.ApplicationUser;
import ba.ribolov.access.model.RoleAssignment;
import ba.ribolov.notifications.api.EmailDelivery;
import ba.ribolov.organizations.model.Organization;
import ba.ribolov.organizations.model.OrganizationType;
import ba.ribolov.people.internal.application.AccountInvitationDelivery;
import ba.ribolov.people.internal.application.AccountLinking;
import ba.ribolov.people.internal.application.PersonRegistry;
import ba.ribolov.people.internal.domain.AccountInvitation;
import ba.ribolov.people.model.VerificationMethod;
import jakarta.persistence.EntityManager;
import jakarta.persistence.EntityNotFoundException;
import jakarta.persistence.OptimisticLockException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest
@ActiveProfiles("test")
@AutoConfigureMockMvc
@Transactional
class AccountLinkingTests {
    private static final Instant START = Instant.parse("2026-12-04T10:00:00Z");
    private static final String ISSUER = "https://identity.example.test";
    private static final String EMAIL = "marko@example.test";
    @Autowired EntityManager em;
    @Autowired PersonRegistry registry;
    @Autowired AccountLinking linking;
    @Autowired AccountInvitationDelivery delivery;
    @Autowired OneTimeLinks links;
    @Autowired AccessContextService contexts;
    @Autowired MockMvc mvc;
    @MockitoBean Clock clock;
    @MockitoBean EmailDelivery mail;
    private Instant now;
    private Organization association;
    private RoleAssignment operator, admin;

    @BeforeEach
    void fixture() {
        now = START;
        when(clock.instant()).thenAnswer(invocation -> now);
        association = organization("Udruženje Vrbas");
        operator = context(Role.OPERATOR, association, "operator");
        admin = context(Role.ASSOCIATION_ADMIN, association, "admin");
    }

    @Test
    void acceptanceConnectsOwnAccountWithAnglerRoleAndIsSingleUse() {
        var person = person("Marko", "Šarić");
        // Staff must have checked the identity in person before an account can be connected.
        assertThatThrownBy(() -> linking.invite(staff("operator"), operator.getId(), person.person().id(),
                new AccountLinking.Invite(person.person().version(), EMAIL))).isInstanceOf(IllegalStateException.class);
        var verified = confirmIdentity(person);
        var invited = linking.invite(staff("operator"), operator.getId(), verified.person().id(),
                new AccountLinking.Invite(verified.person().version(), " Marko@Example.TEST "));
        assertThat(invited.account()).isNull();
        assertThat(invited.invitation().status()).isEqualTo("PENDING");
        assertThat(invited.invitation().email()).isEqualTo(EMAIL);
        assertThat(invited.invitation().expiresAt()).isEqualTo(START.plus(Duration.ofHours(48)));
        assertThatThrownBy(() -> linking.invite(staff("admin"), admin.getId(), verified.person().id(),
                new AccountLinking.Invite(verified.person().version(), EMAIL))).isInstanceOf(IllegalStateException.class);

        String token = links.token("account-link", invited.invitation().id());
        assertThat(em.find(AccountInvitation.class, invited.invitation().id()).getTokenHash()).doesNotContain(token.substring(37));
        // A link of another feature made for the same identifier does not open this invitation.
        assertThatThrownBy(() -> linking.preview(recipient(EMAIL, true), links.token("invitation", invited.invitation().id())))
                .isInstanceOf(EntityNotFoundException.class);
        var preview = linking.preview(recipient(EMAIL, true), token);
        assertThat(preview.organization()).isEqualTo("Udruženje Vrbas");
        assertThat(preview.lastName()).isEqualTo("Šarić");
        assertThat(contexts.available(ISSUER, "recipient")).as("Opening a link changes nothing").isEmpty();

        // Connecting needs a code sent to the invited address; the mail names the association only.
        assertThatThrownBy(() -> linking.accept(recipient(EMAIL, true), token, "123456")).isInstanceOf(IllegalStateException.class);
        var sent = linking.sendCode(recipient(EMAIL, true), token);
        assertThat(sent.expiresAt()).isEqualTo(START.plus(Duration.ofMinutes(10)));
        assertThat(sent.resendAfter()).isEqualTo(START.plusSeconds(60));
        var text = ArgumentCaptor.forClass(String.class);
        verify(mail).send(eq(EMAIL), eq("Kod za povezivanje naloga"), text.capture());
        assertThat(text.getValue()).contains("Udruženje Vrbas").doesNotContain("Šarić").doesNotContain("1990");
        String code = codeIn(text.getValue());
        assertThat(em.createQuery("select c.codeHash from AccountLinkCode c", String.class).getSingleResult()).doesNotContain(code);
        assertThatThrownBy(() -> linking.sendCode(recipient(EMAIL, true), token))
                .as("A new code waits a minute").isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> linking.accept(recipient(EMAIL, true), token, wrong(code)))
                .isInstanceOf(AccountLinking.WrongCode.class).hasMessageContaining("Preostalo pokušaja: 4");
        assertThat(contexts.available(ISSUER, "recipient")).isEmpty();

        var linked = linking.accept(recipient("MARKO@example.test", true), token, " " + code + " ");
        assertThat(linked.firstName()).isEqualTo("Marko");
        assertThat(contexts.available(ISSUER, "recipient")).singleElement().satisfies(context -> {
            assertThat(context.role()).isEqualTo(Role.ANGLER);
            assertThat(context.organization()).isNull();
        });
        var details = registry.get(staff("operator"), operator.getId(), verified.person().id());
        assertThat(details.account().linkedAt()).isEqualTo(START);
        assertThat(details.invitation().status()).isEqualTo("ACCEPTED");
        assertThatThrownBy(() -> linking.accept(recipient(EMAIL, true), token, code)).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> linking.invite(staff("operator"), operator.getId(), verified.person().id(),
                new AccountLinking.Invite(details.person().version(), EMAIL))).isInstanceOf(IllegalStateException.class);

        var events = registry.events(staff("admin"), admin.getId(), verified.person().id(), 0).items();
        assertThat(events).extracting(PersonRegistry.EventView::action)
                .containsExactlyInAnyOrder("PERSON_REGISTERED", "IDENTITY_VERIFIED", "ACCOUNT_INVITED", "ACCOUNT_LINKED");
        // Staff see that the person connected an account, but not which account it is.
        assertThat(events).filteredOn(event -> event.action().equals("ACCOUNT_LINKED")).singleElement().satisfies(event -> {
            assertThat(event.actor()).isNull();
            assertThat(event.actorRole()).isEqualTo(Role.ANGLER);
        });
    }

    @Test
    void anotherAddressUnverifiedAddressAndWrongExpiredOrForeignCodesCannotAccept() {
        var invited = invite(confirmIdentity(person("Marko", "Šarić")));
        String token = links.token("account-link", invited.invitation().id());
        assertThatThrownBy(() -> linking.sendCode(recipient("drugi@example.test", true), token)).isInstanceOf(EntityNotFoundException.class);
        assertThatThrownBy(() -> linking.accept(recipient("drugi@example.test", true), token, "123456")).isInstanceOf(EntityNotFoundException.class);
        assertThatThrownBy(() -> linking.preview(recipient("drugi@example.test", true), token)).isInstanceOf(EntityNotFoundException.class);
        assertThatThrownBy(() -> linking.sendCode(recipient(EMAIL, false), token)).isInstanceOf(AccessDeniedException.class);
        assertThatThrownBy(() -> linking.accept(recipient(EMAIL, false), token, "123456")).isInstanceOf(AccessDeniedException.class);
        assertThatThrownBy(() -> linking.accept(recipient(EMAIL, true), "nije-veza", "123456")).isInstanceOf(IllegalArgumentException.class);
        verifyNoInteractions(mail);

        // A code belongs to the identity that asked for it.
        String code = sendCode(recipient(EMAIL, true), token);
        var impostor = new PortalAccounts.Caller(ISSUER, "impostor", EMAIL, true, "Marko");
        assertThatThrownBy(() -> linking.accept(impostor, token, code)).isInstanceOf(IllegalStateException.class);

        // Five wrong attempts close the code, even for the right one afterwards.
        for (int attempt = 4; attempt >= 0; attempt--) {
            assertThatThrownBy(() -> linking.accept(recipient(EMAIL, true), token, wrong(code)))
                    .isInstanceOf(AccountLinking.WrongCode.class).hasMessageContaining(attempt > 0 ? "Preostalo" : "Zatražite novi kod");
        }
        assertThatThrownBy(() -> linking.accept(recipient(EMAIL, true), token, code)).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> linking.accept(recipient(EMAIL, true), token, "12a456")).isInstanceOf(IllegalStateException.class);

        // A new code replaces the old one and expires after ten minutes.
        now = now.plusSeconds(60);
        String second = sendCode(recipient(EMAIL, true), token);
        now = now.plus(Duration.ofMinutes(10));
        assertThatThrownBy(() -> linking.accept(recipient(EMAIL, true), token, second)).isInstanceOf(IllegalStateException.class);
        assertThat(users("recipient")).isZero();
        assertThat(registry.get(staff("operator"), operator.getId(), invited.person().id()).account()).isNull();
    }

    @Test
    void failedCodeDeliveryIsReported() {
        var invited = invite(confirmIdentity(person("Marko", "Šarić")));
        doThrow(new IllegalStateException("SMTP failure marko@example.test")).when(mail).send(anyString(), anyString(), anyString());
        assertThatThrownBy(() -> linking.sendCode(recipient(EMAIL, true), links.token("account-link", invited.invitation().id())))
                .isInstanceOf(IllegalStateException.class).hasMessage("Slanje koda nije uspjelo. Pokušajte ponovo za nekoliko minuta.");
    }

    @Test
    void expiredRevokedAndInvalidatedInvitationsAreRejected() {
        var other = organization("Udruženje Sana");
        var foreignOperator = context(Role.OPERATOR, other, "foreign");
        var invited = invite(confirmIdentity(person("Marko", "Šarić")));
        UUID personId = invited.person().id();
        String expired = links.token("account-link", invited.invitation().id());
        now = START.plus(Duration.ofHours(48));
        assertThatThrownBy(() -> linking.accept(recipient(EMAIL, true), expired, "123456")).isInstanceOf(IllegalStateException.class);
        assertThat(registry.get(staff("operator"), operator.getId(), personId).invitation().status()).isEqualTo("EXPIRED");

        // The expired invitation is closed and replaced; its link stays useless.
        var second = linking.invite(staff("operator"), operator.getId(), personId, new AccountLinking.Invite(invited.person().version(), EMAIL));
        assertThat(second.invitation().id()).isNotEqualTo(invited.invitation().id());
        assertThatThrownBy(() -> linking.accept(recipient(EMAIL, true), expired, "123456")).isInstanceOf(IllegalStateException.class);
        String revoked = links.token("account-link", second.invitation().id());
        assertThatThrownBy(() -> linking.revokeInvitation(staff("foreign"), foreignOperator.getId(), personId, second.invitation().id(),
                new AccountLinking.Change(second.invitation().version()))).isInstanceOf(EntityNotFoundException.class);
        assertThatThrownBy(() -> linking.revokeInvitation(staff("operator"), operator.getId(), personId, second.invitation().id(),
                new AccountLinking.Change(-1L))).isInstanceOf(OptimisticLockException.class);
        var afterRevoke = linking.revokeInvitation(staff("operator"), operator.getId(), personId, second.invitation().id(),
                new AccountLinking.Change(second.invitation().version()));
        assertThat(afterRevoke.invitation().status()).isEqualTo("REVOKED");
        assertThatThrownBy(() -> linking.accept(recipient(EMAIL, true), revoked, "123456")).isInstanceOf(IllegalStateException.class);

        // A change of identity data after the invitation needs a new check and a new invitation.
        var third = linking.invite(staff("operator"), operator.getId(), personId, new AccountLinking.Invite(afterRevoke.person().version(), EMAIL));
        String outdated = links.token("account-link", third.invitation().id());
        registry.update(staff("operator"), operator.getId(), personId, new PersonRegistry.Update(third.person().version(),
                "Marko", "Šarić-Ilić", LocalDate.of(1990, 5, 17), "BA", null, null, "Promjena prezimena"));
        assertThatThrownBy(() -> linking.accept(recipient(EMAIL, true), outdated, "123456")).isInstanceOf(IllegalStateException.class);
        assertThat(users("recipient")).isZero();
    }

    @Test
    void invitationOfStaffWhoLeftIsNoLongerValid() {
        var invited = invite(confirmIdentity(person("Marko", "Šarić")));
        operator.revoke(now);
        em.flush();
        assertThatThrownBy(() -> linking.accept(recipient(EMAIL, true), links.token("account-link", invited.invitation().id()), "123456"))
                .isInstanceOf(IllegalStateException.class);
        assertThat(delivery.deliverNext()).isTrue();
        verifyNoInteractions(mail);
    }

    @Test
    void oneAccountRepresentsOnePersonAndDeactivatedAccountIsNotRevived() {
        var first = invite(confirmIdentity(person("Marko", "Šarić")));
        accept(recipient(EMAIL, true), links.token("account-link", first.invitation().id()));
        var second = invite(confirmIdentity(person("Marko", "Šarić-Ilić")));
        String secondToken = links.token("account-link", second.invitation().id());
        String secondCode = sendCode(recipient(EMAIL, true), secondToken);
        assertThatThrownBy(() -> linking.accept(recipient(EMAIL, true), secondToken, secondCode))
                .isInstanceOf(IllegalStateException.class);
        assertThat(registry.get(staff("operator"), operator.getId(), second.person().id()).account()).isNull();

        var inactive = new ApplicationUser(ISSUER, "inactive");
        inactive.updateProfile("Neaktivan", false);
        em.persist(inactive);
        em.flush();
        var third = linking.invite(staff("operator"), operator.getId(), confirmIdentity(person("Ana", "Marić")).person().id(),
                new AccountLinking.Invite(1L, "ana@example.test"));
        var deactivated = new PortalAccounts.Caller(ISSUER, "inactive", "ana@example.test", true, "Ana");
        String thirdToken = links.token("account-link", third.invitation().id());
        String thirdCode = sendCode(deactivated, thirdToken);
        assertThatThrownBy(() -> linking.accept(deactivated, thirdToken, thirdCode))
                .isInstanceOf(AccessDeniedException.class);
        assertThat(inactive.isActive()).isFalse();
    }

    @Test
    void administratorEndsWrongLinkAndPersonCanBeInvitedAgain() {
        var invited = invite(confirmIdentity(person("Marko", "Šarić")));
        UUID personId = invited.person().id();
        accept(recipient(EMAIL, true), links.token("account-link", invited.invitation().id()));
        var linked = registry.get(staff("admin"), admin.getId(), personId);
        assertThatThrownBy(() -> linking.unlink(staff("operator"), operator.getId(), personId,
                new AccountLinking.Unlink(linked.account().version(), "Pogrešan nalog"))).isInstanceOf(AccessDeniedException.class);
        assertThatThrownBy(() -> linking.unlink(staff("admin"), admin.getId(), personId,
                new AccountLinking.Unlink(linked.account().version(), " "))).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> linking.unlink(staff("admin"), admin.getId(), personId,
                new AccountLinking.Unlink(-1L, "Pogrešan nalog"))).isInstanceOf(OptimisticLockException.class);
        var ended = linking.unlink(staff("admin"), admin.getId(), personId, new AccountLinking.Unlink(linked.account().version(), "Pogrešan nalog"));
        assertThat(ended.account()).isNull();
        assertThatThrownBy(() -> linking.unlink(staff("admin"), admin.getId(), personId, new AccountLinking.Unlink(0L, "Ponovo")))
                .isInstanceOf(IllegalStateException.class);
        // The account itself stays; it only stops representing this person.
        assertThat(contexts.available(ISSUER, "recipient")).extracting(AccessContextView::role).containsExactly(Role.ANGLER);
        assertThat(registry.events(staff("admin"), admin.getId(), personId, 0).items())
                .filteredOn(event -> event.action().equals("ACCOUNT_UNLINKED")).singleElement()
                .satisfies(event -> { assertThat(event.reason()).isEqualTo("Pogrešan nalog"); assertThat(event.actor()).isEqualTo("admin"); });

        now = now.plusSeconds(60);
        var again = linking.invite(staff("operator"), operator.getId(), personId, new AccountLinking.Invite(ended.person().version(), "novi@example.test"));
        var other = new PortalAccounts.Caller(ISSUER, "other", "novi@example.test", true, "Marko Š.");
        accept(other, links.token("account-link", again.invitation().id()));
        assertThat(registry.get(staff("admin"), admin.getId(), personId).account().linkedAt()).isEqualTo(now);
    }

    @Test
    void deliveryRetriesTheSameLinkAndSendsNoPersonalData() {
        var invited = invite(confirmIdentity(person("Marko", "Šarić")));
        String token = links.token("account-link", invited.invitation().id());
        doThrow(new IllegalStateException("SMTP failure")).doNothing().when(mail).send(anyString(), anyString(), anyString());
        assertThat(delivery.deliverNext()).isTrue();
        var entity = em.find(AccountInvitation.class, invited.invitation().id());
        assertThat(entity.getAttempts()).isEqualTo(1);
        assertThat(entity.getSentAt()).isNull();
        assertThat(delivery.deliverNext()).as("The next attempt waits").isFalse();
        now = START.plusSeconds(180);
        assertThat(delivery.deliverNext()).isTrue();
        assertThat(entity.getSentAt()).isEqualTo(now);
        assertThat(entity.getExpiresAt()).isEqualTo(invited.invitation().expiresAt());
        var text = ArgumentCaptor.forClass(String.class);
        verify(mail, times(2)).send(eq(EMAIL), anyString(), text.capture());
        assertThat(text.getValue()).contains("#account=" + token).contains("Udruženje Vrbas").doesNotContain("Šarić").doesNotContain("1990");
        assertThat(delivery.deliverNext()).isFalse();
        assertThat(registry.get(staff("operator"), operator.getId(), invited.person().id()).account()).as("Sending never connects").isNull();

        var revoked = invite(confirmIdentity(person("Ana", "Marić")));
        linking.revokeInvitation(staff("operator"), operator.getId(), revoked.person().id(), revoked.invitation().id(),
                new AccountLinking.Change(revoked.invitation().version()));
        assertThat(delivery.deliverNext()).isFalse();
        verifyNoMoreInteractions(mail);
    }

    @Test
    void httpKeepsTheLinkInTheBodyAndRequiresCsrfAndTheEmailCode() throws Exception {
        var invited = invite(confirmIdentity(person("Marko", "Šarić")));
        String token = links.token("account-link", invited.invitation().id());
        String body = "{\"token\":\"" + token + "\"}";
        mvc.perform(post("/api/v1/account-invitations/code").with(login("recipient", EMAIL, now)).contentType("application/json").content(body))
                .andExpect(status().isForbidden());
        mvc.perform(post("/api/v1/account-invitations/preview").with(csrf()).with(login("recipient", "drugi@example.test", now))
                        .contentType("application/json").content(body))
                .andExpect(status().isNotFound());
        // A login made long ago is enough: the code is the fresh proof.
        mvc.perform(post("/api/v1/account-invitations/preview").with(csrf()).with(login("recipient", EMAIL, now.minusSeconds(3600)))
                        .contentType("application/json").content(body))
                .andExpect(status().isOk()).andExpect(jsonPath("$.lastName").value("Šarić")).andExpect(header().string("Cache-Control", "no-store"));
        mvc.perform(post("/api/v1/account-invitations/code").with(csrf()).with(login("recipient", EMAIL, now.minusSeconds(3600)))
                        .contentType("application/json").content(body))
                .andExpect(status().isOk()).andExpect(jsonPath("$.expiresAt").exists()).andExpect(header().string("Cache-Control", "no-store"));
        var text = ArgumentCaptor.forClass(String.class);
        verify(mail).send(eq(EMAIL), anyString(), text.capture());
        String code = codeIn(text.getValue());
        String withCode = "{\"token\":\"" + token + "\",\"code\":\"" + code + "\"}";
        mvc.perform(post("/api/v1/account-invitations/accept").with(login("recipient", EMAIL, now)).contentType("application/json").content(withCode))
                .andExpect(status().isForbidden());
        mvc.perform(post("/api/v1/account-invitations/accept").with(csrf()).with(login("recipient", EMAIL, now))
                        .contentType("application/json").content("{\"token\":\"" + token + "\",\"code\":\"" + wrong(code) + "\"}"))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.detail").value("Kod nije ispravan. Preostalo pokušaja: 4."));
        mvc.perform(post("/api/v1/account-invitations/accept").with(csrf()).with(login("recipient", EMAIL, now))
                        .contentType("application/json").content(withCode))
                .andExpect(status().isOk()).andExpect(jsonPath("$.organization").value("Udruženje Vrbas"));
        mvc.perform(post("/api/v1/account-invitations/accept").with(csrf()).with(login("recipient", EMAIL, now))
                        .contentType("application/json").content(withCode))
                .andExpect(status().isConflict());
        mvc.perform(post("/api/v1/people/" + invited.person().id() + "/account/unlink").header("X-Access-Context", operator.getId()).with(csrf())
                        .with(login("operator", "operator@example.test", now)).contentType("application/json").content("{\"version\":0,\"reason\":\"Test\"}"))
                .andExpect(status().isForbidden());
    }

    private org.springframework.test.web.servlet.request.RequestPostProcessor login(String subject, String email, Instant authenticatedAt) {
        return oidcLogin().idToken(token -> token.subject(subject).claim("iss", ISSUER)
                .claim("auth_time", authenticatedAt.getEpochSecond()).claim("email", email).claim("email_verified", true));
    }
    private PersonRegistry.Details person(String firstName, String lastName) {
        return registry.register(staff("operator"), operator.getId(),
                new PersonRegistry.Register(firstName, lastName, LocalDate.of(1990, 5, 17), "BA", null, null, true));
    }
    private PersonRegistry.Details confirmIdentity(PersonRegistry.Details person) {
        return registry.verifyIdentity(staff("operator"), operator.getId(), person.person().id(),
                new PersonRegistry.Verify(person.person().version(), VerificationMethod.ID_CARD, null));
    }
    private PersonRegistry.Details invite(PersonRegistry.Details person) {
        return linking.invite(staff("operator"), operator.getId(), person.person().id(), new AccountLinking.Invite(person.person().version(), EMAIL));
    }
    private long users(String subject) {
        return em.createQuery("select count(u) from ApplicationUser u where u.subject = :subject", Long.class).setParameter("subject", subject).getSingleResult();
    }
    private OperationalAccess.Caller staff(String subject) { return new OperationalAccess.Caller(ISSUER, subject); }
    private PortalAccounts.Caller recipient(String email, boolean verified) {
        return new PortalAccounts.Caller(ISSUER, "recipient", email, verified, "Marko Šarić");
    }
    /** Asks for a code and reads it from the message that would be sent. */
    private String sendCode(PortalAccounts.Caller caller, String token) {
        clearInvocations(mail);
        linking.sendCode(caller, token);
        var text = ArgumentCaptor.forClass(String.class);
        verify(mail).send(anyString(), eq("Kod za povezivanje naloga"), text.capture());
        return codeIn(text.getValue());
    }
    private AccountLinking.Linked accept(PortalAccounts.Caller caller, String token) {
        return linking.accept(caller, token, sendCode(caller, token));
    }
    private static String codeIn(String text) {
        var match = java.util.regex.Pattern.compile("\\b([0-9]{6})\\b").matcher(text);
        assertThat(match.find()).as("The message contains a six-digit code").isTrue();
        return match.group(1);
    }
    private static String wrong(String code) { return code.equals("000000") ? "000001" : "000000"; }
    private Organization organization(String name) {
        var organization = new Organization(name, OrganizationType.ASSOCIATION, null, null);
        em.persist(organization);
        return organization;
    }
    private RoleAssignment context(Role role, Organization organization, String subject) {
        var user = new ApplicationUser(ISSUER, subject);
        user.updateProfile(subject, true);
        em.persist(user);
        var grant = new RoleAssignment(user, role, organization, START.minusSeconds(3600), null);
        em.persist(grant);
        em.flush();
        return grant;
    }
}
