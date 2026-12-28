package ba.ribolov.site.internal;

import ba.ribolov.access.api.OperationalAccess;
import ba.ribolov.access.api.PortalAccounts.Caller;
import ba.ribolov.access.api.Role;
import ba.ribolov.access.model.ApplicationUser;
import ba.ribolov.access.model.RoleAssignment;
import ba.ribolov.inbox.internal.AnglerInbox;
import ba.ribolov.rules.internal.application.FishingBanRegister;
import ba.ribolov.access.internal.application.AccessContextService;
import ba.ribolov.organizations.model.Organization;
import ba.ribolov.organizations.model.OrganizationType;
import ba.ribolov.people.internal.application.SelfRegistration;
import ba.ribolov.waters.model.*;
import jakarta.persistence.EntityManager;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;
import static org.assertj.core.api.Assertions.assertThat;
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
    @Autowired FavoriteWaters favorites;
    @Autowired PublicWaters waters;
    @Autowired FishingBanRegister bans;
    @Autowired AnglerInbox inbox;

    private UUID angler(String name) {
        var person = new Caller(ISSUER, name, name + "@example.test", true, name);
        registration.open(person, new SelfRegistration.Open(name, "Test", LocalDate.of(1990, 1, 1), "BA", null));
        return contexts.available(ISSUER, name).getFirst().id();
    }

    @Test
    void aFollowerCanReadThePublicationAndTheWithdrawalSeparately() throws Exception {
        var role = angler("Marko");
        var other = angler("Ana");
        var marko = new Caller(ISSUER, "Marko", null, false, null);
        var login = oidcLogin().idToken(t -> t.subject("Marko").claim("iss", ISSUER));
        var second = oidcLogin().idToken(t -> t.subject("Ana").claim("iss", ISSUER));
        var club = new Organization("Ribari", OrganizationType.ASSOCIATION, null, null);
        var river = new FishingArea("Donji tok");
        var period = new AreaJurisdiction(river, club, Instant.now().minusSeconds(300), null, "Odluka");
        var guide = new AreaGuide(period);
        guide.edit("Vrbas", AreaGuide.Kind.RIVER, null, null, null, "Pravila", true);
        var user = new ApplicationUser(ISSUER, "admin");
        user.updateProfile("Upravnik", true);
        var admin = new RoleAssignment(user, Role.ASSOCIATION_ADMIN, club, Instant.now().minusSeconds(60), null);
        var manager = new OperationalAccess.Caller(ISSUER, "admin");
        for (var entity : List.of(club, river, period, guide, user, admin)) em.persist(entity);
        em.flush();
        favorites.add(marko, role, waters.location(river.getId()));
        var tomorrow = LocalDate.now(ZoneId.of("Europe/Sarajevo")).plusDays(1);
        var ban = bans.publish(manager, admin.getId(), new FishingBanRegister.Publish(river.getId(), tomorrow, null, "Mrijest"));
        var first = inbox.overview(marko, role);
        assertThat(first.unread()).isOne();
        var item = first.items().getFirst();
        assertThat(item.kind()).isEqualTo(AnglerInbox.Kind.BAN_PUBLISHED);
        assertThat(item.targetId()).isEqualTo(river.getId());
        assertThat(item.subject()).isEqualTo("Vrbas");
        assertThat(item.organizationName()).isEqualTo("Ribari");
        assertThat(item.occurredAt()).isEqualTo(ban.createdAt());
        var url = "/api/v1/portal/notifications";
        var body = "{\"ids\":[\"" + item.id() + "\"]}";
        mvc.perform(get(url).with(second).header(CONTEXT, other)).andExpect(jsonPath("$.items").isEmpty());
        mvc.perform(post(url + "/read").with(second).with(csrf()).header(CONTEXT, other)
                .contentType("application/json").content(body)).andExpect(status().isNotFound());

        bans.lift(manager, admin.getId(), ban.id(), new FishingBanRegister.Lift(ban.version(), "Interna napomena"));
        mvc.perform(post(url + "/read").with(login).with(csrf()).header(CONTEXT, role)
                .contentType("application/json").content(body)).andExpect(status().isOk())
                .andExpect(jsonPath("$.unread").value(1))
                .andExpect(jsonPath("$.items[0].kind").value("BAN_WITHDRAWN"))
                .andExpect(jsonPath("$.items[1].read").value(true))
                .andExpect(content().string(org.hamcrest.Matchers.not(org.hamcrest.Matchers.containsString("Interna napomena"))));
        favorites.remove(marko, role, river.getId());
        assertThat(inbox.overview(marko, role).items()).isEmpty();
        mvc.perform(post(url + "/read").with(login).with(csrf()).header(CONTEXT, role)
                .contentType("application/json").content(body)).andExpect(status().isNotFound());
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
