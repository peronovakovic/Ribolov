package ba.ribolov.people.internal;

import ba.ribolov.access.api.OperationalAccess;
import ba.ribolov.access.api.ReauthenticationRequired;
import ba.ribolov.access.api.Role;
import ba.ribolov.access.model.ApplicationUser;
import ba.ribolov.access.model.RoleAssignment;
import ba.ribolov.organizations.model.Organization;
import ba.ribolov.organizations.model.OrganizationType;
import ba.ribolov.people.internal.application.DuplicateCandidates;
import ba.ribolov.people.internal.application.PersonRegistry;
import ba.ribolov.people.model.*;
import jakarta.persistence.EntityManager;
import jakarta.persistence.EntityNotFoundException;
import jakarta.persistence.OptimisticLockException;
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
import org.springframework.transaction.annotation.Transactional;
import static org.assertj.core.api.Assertions.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest
@ActiveProfiles("test")
@AutoConfigureMockMvc
@Transactional
class PeopleTests {
    private static final String ISSUER = "https://identity.example.test";
    private static final LocalDate BIRTH = LocalDate.of(1990, 5, 17);
    @Autowired EntityManager em;
    @Autowired PersonRegistry registry;
    @Autowired MockMvc mvc;

    @Test
    void staffKeepOnlyPeopleRecordedByTheirOwnAssociation() {
        var a = organization("Udruženje A", OrganizationType.ASSOCIATION);
        var b = organization("Udruženje B", OrganizationType.ASSOCIATION);
        var operatorA = context(Role.OPERATOR, a, "operator-a");
        var adminA = context(Role.ASSOCIATION_ADMIN, a, "admin-a");
        var operatorB = context(Role.OPERATOR, b, "operator-b");
        var wardenA = context(Role.WARDEN, a, "warden-a");
        var system = context(Role.SYSTEM_ADMIN, null, "system");

        // A person needs neither an account nor an e-mail address.
        var created = registry.register(caller("operator-a"), operatorA.getId(), register("  Marko ", "Šarić", BIRTH, false));
        assertThat(created.person().firstName()).isEqualTo("Marko");
        assertThat(created.person().email()).isNull();
        assertThat(created.person().residenceCountry()).isEqualTo("BA");
        assertThat(created.person().identityStatus()).isEqualTo(IdentityStatus.UNVERIFIED);
        assertThat(created.registeredBy()).isEqualTo("operator-a");
        UUID id = created.person().id();
        em.flush();
        em.clear(); // Reload the relations as a later request would.
        assertThat(em.find(Person.class, id).getRegistrations()).singleElement()
                .satisfies(link -> assertThat(link.getOrganization().getId()).isEqualTo(a.getId()));

        for (String search : new String[] {"", "saric marko", "ŠARIĆ", "mar"})
            assertThat(registry.list(caller("operator-a"), operatorA.getId(), search, 0).items()).as(search)
                    .extracting(PersonRegistry.View::id).containsExactly(id);
        assertThat(registry.list(caller("operator-a"), operatorA.getId(), "marko petrovic", 0).items()).isEmpty();
        assertThat(registry.get(caller("admin-a"), adminA.getId(), id).person().lastName()).isEqualTo("Šarić");

        // Another association neither finds nor changes the person, and learns nothing about their existence.
        assertThat(registry.list(caller("operator-b"), operatorB.getId(), "", 0).items()).isEmpty();
        assertThatThrownBy(() -> registry.get(caller("operator-b"), operatorB.getId(), id)).isInstanceOf(EntityNotFoundException.class);
        assertThatThrownBy(() -> registry.update(caller("operator-b"), operatorB.getId(), id,
                new PersonRegistry.Update(0L, "Marko", "Šarić", BIRTH, "BA", null, null, "Tuđa osoba"))).isInstanceOf(EntityNotFoundException.class);
        assertThatThrownBy(() -> registry.verifyIdentity(caller("operator-b"), operatorB.getId(), id,
                new PersonRegistry.Verify(0L, VerificationMethod.ID_CARD, null))).isInstanceOf(EntityNotFoundException.class);
        var same = registry.register(caller("operator-b"), operatorB.getId(), register("Marko", "Šarić", BIRTH, false));
        assertThat(same.person().id()).isNotEqualTo(id);
        assertThat(registry.list(caller("operator-a"), operatorA.getId(), "", 0).items()).hasSize(1);

        // The system level, wardens, a foreign context and a session without the second factor have no access.
        assertThatThrownBy(() -> registry.list(caller("system"), system.getId(), "", 0)).isInstanceOf(AccessDeniedException.class);
        assertThatThrownBy(() -> registry.list(caller("warden-a"), wardenA.getId(), "", 0)).isInstanceOf(AccessDeniedException.class);
        assertThatThrownBy(() -> registry.list(caller("operator-b"), operatorA.getId(), "", 0)).isInstanceOf(AccessDeniedException.class);
        assertThatThrownBy(() -> registry.list(new OperationalAccess.Caller(ISSUER, "operator-a", "1", Instant.now()), operatorA.getId(), "", 0))
                .isInstanceOf(ReauthenticationRequired.class);
    }

    @Test
    void duplicateCandidatesMustBeConfirmedAndNothingIsMerged() {
        var a = organization("Udruženje A", OrganizationType.ASSOCIATION);
        var operator = context(Role.OPERATOR, a, "operator-a");
        var first = registry.register(caller("operator-a"), operator.getId(), register("Đorđe", "Ilić-Savić", BIRTH, false));

        assertThatThrownBy(() -> registry.register(caller("operator-a"), operator.getId(), register(" ĐORĐE", "ilić  savić", BIRTH, false)))
                .isInstanceOfSatisfying(DuplicateCandidates.class, error ->
                        assertThat(error.candidates()).extracting(PersonRegistry.View::id).containsExactly(first.person().id()));
        assertThatThrownBy(() -> registry.register(caller("operator-a"), operator.getId(), register("Dorde", "Ilic Savic", BIRTH, false)))
                .isInstanceOf(DuplicateCandidates.class);
        // A different birth date or spelling is another person; a confirmed match is saved as a separate record.
        registry.register(caller("operator-a"), operator.getId(), register("Đorđe", "Ilić-Savić", BIRTH.plusDays(1), false));
        registry.register(caller("operator-a"), operator.getId(), register("Djordje", "Ilić-Savić", BIRTH, false));
        var confirmed = registry.register(caller("operator-a"), operator.getId(), register("Đorđe", "Ilić-Savić", BIRTH, true));
        assertThat(confirmed.person().id()).isNotEqualTo(first.person().id());
        assertThat(registry.list(caller("operator-a"), operator.getId(), "ilic", 0).items()).hasSize(4);
    }

    @Test
    void identityCheckIsRecordedAndIdentityChangeRequiresNewCheck() {
        var a = organization("Udruženje A", OrganizationType.ASSOCIATION);
        var b = organization("Udruženje B", OrganizationType.ASSOCIATION);
        var operator = context(Role.OPERATOR, a, "operator-a");
        var admin = context(Role.ASSOCIATION_ADMIN, a, "admin-a");
        var adminB = context(Role.ASSOCIATION_ADMIN, b, "admin-b");
        var created = registry.register(caller("operator-a"), operator.getId(), register("Marko", "Šarić", BIRTH, false));
        UUID id = created.person().id();

        assertThatThrownBy(() -> registry.verifyIdentity(caller("operator-a"), operator.getId(), id,
                new PersonRegistry.Verify(created.person().version(), VerificationMethod.OTHER, " "))).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> registry.verifyIdentity(caller("operator-a"), operator.getId(), id,
                new PersonRegistry.Verify(-1L, VerificationMethod.ID_CARD, null))).isInstanceOf(OptimisticLockException.class);
        em.clear();
        var verified = registry.verifyIdentity(caller("admin-a"), admin.getId(), id,
                new PersonRegistry.Verify(created.person().version(), VerificationMethod.ID_CARD, null));
        assertThat(verified.person().identityStatus()).isEqualTo(IdentityStatus.VERIFIED);
        assertThat(verified.person().version()).isGreaterThan(created.person().version());
        assertThat(verified.verifications()).singleElement().satisfies(check -> {
            assertThat(check.method()).isEqualTo(VerificationMethod.ID_CARD);
            assertThat(check.verifiedBy()).isEqualTo("admin-a");
        });

        // Contact data does not affect the identity check; a new name or birth date does.
        var contact = registry.update(caller("operator-a"), operator.getId(), id, new PersonRegistry.Update(verified.person().version(),
                "Marko", "Šarić", BIRTH, "rs", " Marko@Example.TEST ", "+387 65 123-456", "Dopuna kontakta"));
        assertThat(contact.person().identityStatus()).isEqualTo(IdentityStatus.VERIFIED);
        assertThat(contact.person().email()).isEqualTo("marko@example.test");
        assertThat(contact.person().residenceCountry()).isEqualTo("RS");
        assertThatThrownBy(() -> registry.update(caller("operator-a"), operator.getId(), id, new PersonRegistry.Update(contact.person().version(),
                "Marko", "Šarić-Ilić", BIRTH, "RS", null, null, " "))).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> registry.update(caller("operator-a"), operator.getId(), id, new PersonRegistry.Update(verified.person().version(),
                "Marko", "Šarić-Ilić", BIRTH, "RS", null, null, "Zastarjelo"))).isInstanceOf(OptimisticLockException.class);
        var renamed = registry.update(caller("operator-a"), operator.getId(), id, new PersonRegistry.Update(contact.person().version(),
                "Marko", "Šarić-Ilić", BIRTH, null, null, null, "Promjena prezimena nakon vjenčanja"));
        assertThat(renamed.person().identityStatus()).isEqualTo(IdentityStatus.UNVERIFIED);
        assertThat(renamed.person().residenceCountry()).isNull();
        assertThat(renamed.verifications()).hasSize(1);
        assertThat(registry.list(caller("operator-a"), operator.getId(), "ilic", 0).items()).hasSize(1);

        var events = registry.events(caller("admin-a"), admin.getId(), id, 0).items();
        assertThat(events).extracting(PersonRegistry.EventView::action)
                .containsExactlyInAnyOrder("PERSON_REGISTERED", "IDENTITY_VERIFIED", "PERSON_UPDATED", "PERSON_UPDATED");
        assertThat(events).filteredOn(event -> event.previousLastName() != null).singleElement().satisfies(event -> {
            assertThat(event.previousLastName()).isEqualTo("Šarić");
            assertThat(event.previousBirthDate()).isEqualTo(BIRTH);
            assertThat(event.reason()).isEqualTo("Promjena prezimena nakon vjenčanja");
            assertThat(event.actor()).isEqualTo("operator-a");
            assertThat(event.actorRole()).isEqualTo(Role.OPERATOR);
        });
        assertThatThrownBy(() -> registry.events(caller("operator-a"), operator.getId(), id, 0)).isInstanceOf(AccessDeniedException.class);
        assertThatThrownBy(() -> registry.events(caller("admin-b"), adminB.getId(), id, 0)).isInstanceOf(EntityNotFoundException.class);
    }

    @Test
    void domainRejectsMinorsFutureDatesAndInvalidContactData() {
        var today = LocalDate.now(ZoneId.of("Europe/Sarajevo"));
        assertThat(Person.normalize("  Đorđe   ŠARIĆ-Ilić ")).isEqualTo("dorde saric ilic");
        assertThat(new Person("Ana", "Marić", today.minusYears(18), null, null, null, today).getBirthDate()).isEqualTo(today.minusYears(18));
        assertThatThrownBy(() -> new Person("Ana", "Marić", today.minusYears(18).plusDays(1), null, null, null, today)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new Person("Ana", "Marić", today.plusDays(1), null, null, null, today)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new Person("Ana", "Marić", null, null, null, null, today)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new Person(" ", "Marić", BIRTH, null, null, null, today)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new Person("Ana", "---", BIRTH, null, null, null, today)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new Person("Ana", "Marić", BIRTH, "XX", null, null, today)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new Person("Ana", "Marić", BIRTH, "BA", "nije-adresa", null, today)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new Person("Ana", "Marić", BIRTH, "BA", null, "abc", today)).isInstanceOf(IllegalArgumentException.class);

        var association = organization("Udruženje", OrganizationType.ASSOCIATION);
        var warden = context(Role.WARDEN, association, "warden");
        var system = context(Role.SYSTEM_ADMIN, null, "system");
        var person = new Person("Ana", "Marić", BIRTH, "BA", null, null, today);
        assertThatThrownBy(() -> new PersonRegistration(person, warden, Instant.now())).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new PersonRegistration(person, system, Instant.now())).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new IdentityVerification(person, warden, VerificationMethod.ID_CARD, null, Instant.now())).isInstanceOf(IllegalArgumentException.class);
        assertThat(person.getIdentityStatus()).isEqualTo(IdentityStatus.UNVERIFIED);
    }

    @Test
    void httpRequiresCsrfAndSecondFactorAndReturnsCandidatesOnConflict() throws Exception {
        var a = organization("Udruženje A", OrganizationType.ASSOCIATION);
        var operator = context(Role.OPERATOR, a, "operator-a");
        String body = "{\"firstName\":\"Marko\",\"lastName\":\"Šarić\",\"birthDate\":\"1990-05-17\",\"residenceCountry\":\"BA\"}";
        mvc.perform(post("/api/v1/people").header("X-Access-Context", operator.getId())
                        .with(oidcLogin().idToken(t -> t.subject("operator-a").claim("iss", ISSUER).claim("acr", "2")))
                        .contentType("application/json").content(body))
                .andExpect(status().isForbidden());
        mvc.perform(post("/api/v1/people").header("X-Access-Context", operator.getId()).with(csrf())
                        .with(oidcLogin().idToken(t -> t.subject("operator-a").claim("iss", ISSUER).claim("acr", "1")))
                        .contentType("application/json").content(body))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.reauthenticate").value(true));
        // Everyday records need the second factor, but not a login repeated within the last five minutes.
        var created = mvc.perform(post("/api/v1/people").header("X-Access-Context", operator.getId()).with(csrf())
                        .with(oidcLogin().idToken(t -> t.subject("operator-a").claim("iss", ISSUER).claim("acr", "2").claim("auth_time", Instant.now().minusSeconds(1200).getEpochSecond())))
                        .contentType("application/json").content(body))
                .andExpect(status().isCreated()).andExpect(jsonPath("$.person.lastName").value("Šarić"))
                .andExpect(jsonPath("$.person.birthDate").value("1990-05-17"))
                .andExpect(header().string("Cache-Control", "no-store")).andReturn();
        String id = com.jayway.jsonpath.JsonPath.read(created.getResponse().getContentAsString(java.nio.charset.StandardCharsets.UTF_8), "$.person.id");
        mvc.perform(post("/api/v1/people").header("X-Access-Context", operator.getId()).with(csrf())
                        .with(oidcLogin().idToken(t -> t.subject("operator-a").claim("iss", ISSUER).claim("acr", "2")))
                        .contentType("application/json").content(body))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.candidates[0].id").value(id));
        mvc.perform(get("/api/v1/people").param("search", "saric").header("X-Access-Context", operator.getId())
                        .with(oidcLogin().idToken(t -> t.subject("operator-a").claim("iss", ISSUER).claim("acr", "2"))))
                .andExpect(status().isOk()).andExpect(jsonPath("$.items[0].id").value(id)).andExpect(jsonPath("$.hasNext").value(false));
        mvc.perform(post("/api/v1/people").header("X-Access-Context", operator.getId()).with(csrf())
                        .with(oidcLogin().idToken(t -> t.subject("operator-a").claim("iss", ISSUER).claim("acr", "2")))
                        .contentType("application/json").content("{\"firstName\":\"Marko\",\"lastName\":\"Šarić\",\"birthDate\":\"17.05.1990.\"}"))
                .andExpect(status().isBadRequest());
        mvc.perform(get("/api/v1/people/" + id + "/events").header("X-Access-Context", operator.getId())
                        .with(oidcLogin().idToken(t -> t.subject("operator-a").claim("iss", ISSUER).claim("acr", "2"))))
                .andExpect(status().isForbidden());
    }

    private PersonRegistry.Register register(String firstName, String lastName, LocalDate birthDate, boolean confirmedDistinct) {
        return new PersonRegistry.Register(firstName, lastName, birthDate, "ba", null, null, confirmedDistinct);
    }
    private OperationalAccess.Caller caller(String subject) { return new OperationalAccess.Caller(ISSUER, subject, "2", Instant.now()); }
    private Organization organization(String name, OrganizationType type) { var o = new Organization(name, type, null, null); em.persist(o); return o; }
    private RoleAssignment context(Role role, Organization organization, String subject) {
        var user = new ApplicationUser(ISSUER, subject);
        user.updateProfile(subject, true);
        em.persist(user);
        var grant = new RoleAssignment(user, role, organization, Instant.now().minusSeconds(60), null);
        em.persist(grant); em.flush(); return grant;
    }
}
