package ba.ribolov.site.internal;

import ba.ribolov.access.api.PortalAccounts.Caller;
import ba.ribolov.access.internal.application.AccessContextService;
import ba.ribolov.organizations.model.Organization;
import ba.ribolov.organizations.model.OrganizationType;
import ba.ribolov.people.internal.application.SelfRegistration;
import ba.ribolov.waters.model.*;
import jakarta.persistence.EntityManager;
import java.time.Instant;
import java.time.LocalDate;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Transactional
class FavoriteWatersTests {
    private static final String ISSUER = "https://identity.example.test";
    private static final String BASE = "/api/v1/portal/favorite-waters";
    private static final String CONTEXT = "X-Access-Context";
    @Autowired MockMvc mvc;
    @Autowired EntityManager em;
    @Autowired SelfRegistration registration;
    @Autowired AccessContextService contexts;

    private UUID angler(String name) {
        var person = new Caller(ISSUER, name, name + "@example.test", true, name);
        registration.open(person, new SelfRegistration.Open(name, "Test", LocalDate.of(1990, 1, 1), "BA", null));
        return contexts.available(ISSUER, name).getFirst().id();
    }

    @Test
    void onlyOwnerCanSavePublishedWatersAndRemoveThemEvenAfterWithdrawal() throws Exception {
        var role = angler("Marko");
        var other = angler("Ana");
        var login = oidcLogin().idToken(t -> t.subject("Marko").claim("iss", ISSUER));
        var second = oidcLogin().idToken(t -> t.subject("Ana").claim("iss", ISSUER));
        var club = new Organization("Udruženje", OrganizationType.ASSOCIATION, null, null);
        var river = new FishingArea("Vrbas");
        var period = new AreaJurisdiction(river, club, Instant.now().minusSeconds(300), null, "Odluka");
        var guide = new AreaGuide(period);
        guide.edit("Vrbas", AreaGuide.Kind.RIVER, null, null, null, "Pravila", false);
        em.persist(club);
        em.persist(river);
        em.persist(period);
        em.persist(guide);
        em.flush();
        var item = BASE + "/" + river.getId();
        mvc.perform(get(BASE)).andExpect(status().isUnauthorized());
        mvc.perform(get(BASE).with(second).header(CONTEXT, role)).andExpect(status().isForbidden());
        mvc.perform(put(item).with(login).with(csrf()).header(CONTEXT, role)).andExpect(status().isNotFound());
        guide.edit("Vrbas", AreaGuide.Kind.RIVER, null, null, null, "Pravila", true);
        em.flush();
        mvc.perform(put(item).with(login).header(CONTEXT, role)).andExpect(status().isForbidden());
        for (int i = 0; i < 2; i++)
            mvc.perform(put(item).with(login).with(csrf()).header(CONTEXT, role)).andExpect(status().isNoContent());
        mvc.perform(get(BASE).with(second).header(CONTEXT, other)).andExpect(jsonPath("$").isEmpty());
        mvc.perform(delete(item).with(second).with(csrf()).header(CONTEXT, other)).andExpect(status().isNoContent());
        mvc.perform(get(BASE).with(login).header(CONTEXT, role)).andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.length()").value(1)).andExpect(jsonPath("$[0]").value(river.getId().toString()));
        guide.edit("Vrbas", AreaGuide.Kind.RIVER, null, null, null, "Pravila", false);
        em.flush();
        mvc.perform(delete(item).with(login).header(CONTEXT, role)).andExpect(status().isForbidden());
        mvc.perform(delete(item).with(login).with(csrf()).header(CONTEXT, role)).andExpect(status().isNoContent());
        mvc.perform(get(BASE).with(login).header(CONTEXT, role)).andExpect(jsonPath("$").isEmpty());
    }
}
