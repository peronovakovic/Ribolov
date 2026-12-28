package ba.ribolov.people.internal;

import ba.ribolov.access.api.PortalAccounts;
import ba.ribolov.access.api.Role;
import ba.ribolov.access.internal.application.AccessContextService;
import ba.ribolov.people.internal.application.SelfRegistration;
import ba.ribolov.people.model.IdentityStatus;
import ba.ribolov.people.model.PersonAccount;
import jakarta.persistence.EntityManager;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest
@ActiveProfiles("test")
@AutoConfigureMockMvc
@Transactional
class SelfRegistrationTests {
    private static final Instant START = Instant.parse("2026-12-24T10:00:00Z");
    private static final String ISSUER = "https://identity.example.test";
    private static final String EMAIL = "marko@example.test";
    @Autowired EntityManager em;
    @Autowired SelfRegistration registration;
    @Autowired AccessContextService contexts;
    @Autowired MockMvc mvc;
    @MockitoBean Clock clock;

    @BeforeEach
    void fixture() { when(clock.instant()).thenReturn(START); }

    @Test
    void profileIsUnverifiedAndUsesTheVerifiedAddress() {
        var profile = registration.open(caller("Marko@Example.TEST", true), open(LocalDate.of(1990, 5, 17), "BA"));
        assertThat(profile.email()).isEqualTo(EMAIL);
        assertThat(profile.identityStatus()).isEqualTo(IdentityStatus.UNVERIFIED);
        assertThat(contexts.available(ISSUER, "angler")).singleElement().satisfies(context -> {
            assertThat(context.role()).isEqualTo(Role.ANGLER);
            assertThat(context.organization()).isNull();
        });
        var link = em.createQuery("select a from PersonAccount a", PersonAccount.class).getSingleResult();
        assertThat(link.getPerson().getRegistrations()).as("No association keeps the person yet").isEmpty();
        assertThatThrownBy(() -> registration.open(caller(EMAIL, true), open(LocalDate.of(1990, 5, 17), "BA")))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("već postoji");
    }

    @Test
    void unverifiedAddressMinorAndMissingCountryLeaveNoAccount() {
        assertThatThrownBy(() -> registration.open(caller(EMAIL, false), open(LocalDate.of(1990, 5, 17), "BA")))
                .isInstanceOf(AccessDeniedException.class);
        assertThatThrownBy(() -> registration.open(caller(EMAIL, true), open(LocalDate.of(2008, 12, 25), "BA")))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("18");
        assertThatThrownBy(() -> registration.open(caller(EMAIL, true), open(LocalDate.of(1990, 5, 17), " ")))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("državu");
        assertThat(contexts.available(ISSUER, "angler")).isEmpty();
    }

    @Test
    void endedLinkIsNotReplacedByTheCaller() {
        registration.open(caller(EMAIL, true), open(LocalDate.of(1990, 5, 17), "BA"));
        em.createQuery("select a from PersonAccount a", PersonAccount.class).getSingleResult().end(START.plusSeconds(1));
        em.flush();
        assertThatThrownBy(() -> registration.open(caller(EMAIL, true), open(LocalDate.of(1990, 5, 17), "BA")))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("javite se udruženju");
    }

    @Test
    void httpNeedsLoginAndCsrfAndIgnoresAnAddressInTheBody() throws Exception {
        String body = "{\"firstName\":\"Marko\",\"lastName\":\"Šarić\",\"birthDate\":\"1990-05-17\",\"residenceCountry\":\"BA\",\"phone\":null}";
        mvc.perform(post("/api/v1/portal/profile").with(csrf()).contentType("application/json").content(body))
                .andExpect(status().is4xxClientError());
        var login = oidcLogin().idToken(token -> token.subject("angler").claim("iss", ISSUER).claim("email", EMAIL).claim("email_verified", true));
        mvc.perform(post("/api/v1/portal/profile").with(login).contentType("application/json").content(body)).andExpect(status().isForbidden());
        mvc.perform(post("/api/v1/portal/profile").with(login).with(csrf()).contentType("application/json").content(body))
                .andExpect(status().isCreated()).andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.email").value(EMAIL)).andExpect(jsonPath("$.identityStatus").value("UNVERIFIED"));
        mvc.perform(post("/api/v1/portal/profile").with(login).with(csrf()).contentType("application/json").content(body))
                .andExpect(status().isConflict());
    }

    private SelfRegistration.Open open(LocalDate birthDate, String country) {
        return new SelfRegistration.Open("Marko", "Šarić", birthDate, country, null);
    }
    private PortalAccounts.Caller caller(String email, boolean verified) {
        return new PortalAccounts.Caller(ISSUER, "angler", email, verified, "Marko Šarić");
    }
}