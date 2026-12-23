package ba.ribolov.access.internal;

import ba.ribolov.access.api.Role;
import ba.ribolov.access.internal.administration.*;
import ba.ribolov.access.model.*;
import ba.ribolov.organizations.api.OrganizationManagement;
import ba.ribolov.organizations.model.*;
import jakarta.persistence.EntityManager;
import jakarta.persistence.OptimisticLockException;
import java.time.Instant;
import java.util.Arrays;
import java.util.Base64;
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
class OrganizationEmblemTests {
    private static final String ISSUER = "https://identity.example.test";
    private static final byte[] PNG = Base64.getDecoder().decode(
            "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mNkYAAAAAYAAjCB0C8AAAAASUVORK5CYII=");
    @Autowired EntityManager em;
    @Autowired AdministrationService service;
    @Autowired MockMvc mvc;

    @Test
    void associationAdministratorSetsReplacesAndRemovesOwnEmblemWithAudit() {
        var association = organization("Udruženje Vrbas");
        var context = context(Role.ASSOCIATION_ADMIN, association, "admin");
        long version = association.getVersion();
        em.clear(); // Load existing rows as a real HTTP transaction would.
        var set = service.changeEmblem(caller("admin"), context.getId(), association.getId(),
                new OrganizationManagement.ChangeEmblem(version, PNG), "Grb udruženja");
        assertThat(set.emblemUpdatedAt()).isNotNull();
        assertThat(set.version()).isEqualTo(version + 1);
        assertThat(service.organizations(caller("admin"), context.getId(), "", 0).items()).singleElement()
                .satisfies(view -> assertThat(view.emblemUpdatedAt()).isEqualTo(set.emblemUpdatedAt()));
        assertThat(service.emblem(caller("admin"), context.getId(), association.getId()))
                .hasValueSatisfying(emblem -> assertThat(emblem.content()).isEqualTo(PNG));

        byte[] jpeg = Arrays.copyOf(new byte[] { (byte) 0xFF, (byte) 0xD8, (byte) 0xFF, (byte) 0xE0 }, 64);
        em.clear(); // Each change comes in its own request.
        var replaced = service.changeEmblem(caller("admin"), context.getId(), association.getId(),
                new OrganizationManagement.ChangeEmblem(set.version(), jpeg), "Novi grb");
        assertThat(replaced.version()).isGreaterThan(set.version());
        em.clear();
        var removed = service.changeEmblem(caller("admin"), context.getId(), association.getId(),
                new OrganizationManagement.ChangeEmblem(replaced.version(), null), "Uklanjanje grba");
        assertThat(removed.emblemUpdatedAt()).isNull();
        assertThat(service.events(caller("admin"), context.getId(), 0).items())
                .filteredOn(event -> event.action().equals("EMBLEM_CHANGED")).hasSize(3);
    }

    @Test
    void onlyImagesOfAllowedTypeAndSizeAreAccepted() {
        var association = organization("Udruženje");
        var context = context(Role.ASSOCIATION_ADMIN, association, "admin");
        byte[] svg = "<svg xmlns=\"http://www.w3.org/2000/svg\"><script>alert(1)</script></svg>".getBytes();
        byte[] large = Arrays.copyOf(PNG, 262_145);
        for (byte[] image : new byte[][] { svg, large, new byte[0] })
            assertThatThrownBy(() -> service.changeEmblem(caller("admin"), context.getId(), association.getId(),
                    new OrganizationManagement.ChangeEmblem(association.getVersion(), image), "Grb"))
                    .isInstanceOf(IllegalArgumentException.class);
        byte[] webp = Arrays.copyOf("RIFF\0\0\0\0WEBPVP8 ".getBytes(), 32);
        assertThat(service.changeEmblem(caller("admin"), context.getId(), association.getId(),
                new OrganizationManagement.ChangeEmblem(association.getVersion(), webp), "Grb").emblemUpdatedAt()).isNotNull();
    }

    @Test
    void foreignOrganizationsAndStaleFormsAreRejected() {
        var mine = organization("A");
        var foreign = organization("B");
        var context = context(Role.ASSOCIATION_ADMIN, mine, "admin");
        assertThatThrownBy(() -> service.changeEmblem(caller("admin"), context.getId(), foreign.getId(),
                new OrganizationManagement.ChangeEmblem(foreign.getVersion(), PNG), "Grb")).isInstanceOf(AccessDeniedException.class);
        assertThatThrownBy(() -> service.emblem(caller("admin"), context.getId(), foreign.getId())).isInstanceOf(AccessDeniedException.class);
        assertThatThrownBy(() -> service.changeEmblem(caller("admin"), context.getId(), mine.getId(),
                new OrganizationManagement.ChangeEmblem(-1L, PNG), "Grb")).isInstanceOf(OptimisticLockException.class);
        assertThatThrownBy(() -> service.changeEmblem(caller("admin"), context.getId(), mine.getId(),
                new OrganizationManagement.ChangeEmblem(mine.getVersion(), null), "Grb")).isInstanceOf(IllegalArgumentException.class);
        var operator = context(Role.OPERATOR, mine, "operator");
        assertThatThrownBy(() -> service.changeEmblem(caller("operator"), operator.getId(), mine.getId(),
                new OrganizationManagement.ChangeEmblem(mine.getVersion(), PNG), "Grb")).isInstanceOf(AccessDeniedException.class);
    }

    @Test
    void emblemIsUploadedOverHttpAndShownOnlyToHoldersOfTheContext() throws Exception {
        var association = organization("Udruženje");
        var admin = context(Role.ASSOCIATION_ADMIN, association, "admin");
        var warden = context(Role.WARDEN, association, "warden");
        mvc.perform(get("/api/v1/access-contexts/" + warden.getId() + "/emblem").with(login("warden")))
                .andExpect(status().isNotFound());
        mvc.perform(put("/api/v1/admin/organizations/" + association.getId() + "/emblem").header("X-Access-Context", admin.getId())
                        .with(csrf()).with(login("admin")).contentType("application/json")
                        .content("{\"version\":" + association.getVersion() + ",\"image\":\"" + Base64.getEncoder().encodeToString(PNG)
                                + "\",\"reason\":\"Grb udruženja\"}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.emblemUpdatedAt").isNotEmpty());
        mvc.perform(get("/api/v1/access-contexts").with(login("warden")))
                .andExpect(status().isOk()).andExpect(jsonPath("$[0].organization.emblemUpdatedAt").isNotEmpty());
        mvc.perform(get("/api/v1/access-contexts/" + warden.getId() + "/emblem").with(login("warden")))
                .andExpect(status().isOk()).andExpect(content().contentType("image/png")).andExpect(content().bytes(PNG))
                .andExpect(header().string("Content-Security-Policy", "default-src 'none'; sandbox"));
        // Knowing the identifier of someone else's context gives nothing.
        context(Role.OPERATOR, organization("Drugo udruženje"), "stranger");
        mvc.perform(get("/api/v1/access-contexts/" + warden.getId() + "/emblem").with(login("stranger")))
                .andExpect(status().isForbidden());
    }

    private static org.springframework.test.web.servlet.request.RequestPostProcessor login(String subject) {
        return oidcLogin().idToken(t -> t.subject(subject).claim("iss", ISSUER).claim("auth_time", Instant.now().getEpochSecond()));
    }
    private AdminCaller caller(String subject) { return new AdminCaller(ISSUER, subject, Instant.now()); }
    private Organization organization(String name) {
        var o = new Organization(name, OrganizationType.ASSOCIATION, null, null); em.persist(o); em.flush(); return o;
    }
    private RoleAssignment context(Role role, Organization org, String subject) {
        var user = em.createQuery("select u from ApplicationUser u where u.subject = :s", ApplicationUser.class)
                .setParameter("s", subject).getResultStream().findFirst().orElseGet(() -> {
                    var created = new ApplicationUser(ISSUER, subject); created.updateProfile(subject, true); em.persist(created); return created;
                });
        var grant = new RoleAssignment(user, role, org, Instant.now().minusSeconds(60), null);
        em.persist(grant); em.flush(); return grant;
    }
}
