package ba.ribolov.permits.internal;

import ba.ribolov.access.api.OperationalAccess;
import ba.ribolov.access.api.PortalAccounts;
import ba.ribolov.access.api.Role;
import ba.ribolov.access.model.ApplicationUser;
import ba.ribolov.access.model.RoleAssignment;
import ba.ribolov.billing.api.PermitCharges.RecordPayment;
import ba.ribolov.organizations.model.Organization;
import ba.ribolov.organizations.model.OrganizationType;
import ba.ribolov.people.model.IdentityStatus;
import ba.ribolov.people.model.IdentityVerification;
import ba.ribolov.people.model.Person;
import ba.ribolov.people.model.PersonAccount;
import ba.ribolov.people.model.PersonRegistration;
import ba.ribolov.people.model.VerificationMethod;
import ba.ribolov.permits.internal.application.AnglerPermits;
import ba.ribolov.permits.internal.application.IssuedPermits;
import ba.ribolov.permits.internal.application.IssuedPermits.Coverage;
import ba.ribolov.permits.internal.application.IssuedPermits.PermitView;
import ba.ribolov.permits.internal.application.IssuedPermits.Revoke;
import ba.ribolov.permits.internal.application.IssuedPermits.Verdict;
import ba.ribolov.permits.internal.application.PermitCatalog;
import ba.ribolov.permits.internal.application.PermitCatalog.Confirm;
import ba.ribolov.permits.internal.application.PermitCatalog.Draft;
import ba.ribolov.permits.internal.application.PermitRequests;
import ba.ribolov.permits.internal.application.PermitRequests.Submit;
import ba.ribolov.permits.internal.domain.Permit.State;
import ba.ribolov.permits.internal.domain.ProductVersion.Duration;
import ba.ribolov.rules.internal.application.FishingBanRegister;
import ba.ribolov.waters.model.AreaJurisdiction;
import ba.ribolov.waters.model.FishingArea;
import jakarta.persistence.EntityManager;
import jakarta.persistence.EntityNotFoundException;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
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
class IssuedPermitTests {
    private static final String ISSUER = "https://identity.example.test";
    private static final ZoneId ZONE = ZoneId.of("Europe/Sarajevo");
    private static final LocalDate TODAY = LocalDate.now(ZONE);
    @Autowired EntityManager em;
    @Autowired PermitCatalog catalog;
    @Autowired PermitRequests requests;
    @Autowired IssuedPermits permits;
    @Autowired AnglerPermits portal;
    @Autowired FishingBanRegister bans;
    @Autowired MockMvc mvc;

    @Test
    void administratorRevokesAPermitAndTheCheckShowsItAtOnce() {
        var a = organization("Udruženje A");
        var b = organization("Udruženje B");
        var admin = context(Role.ASSOCIATION_ADMIN, a, "admin-a");
        var operator = context(Role.OPERATOR, a, "operator-a");
        var warden = context(Role.WARDEN, a, "warden-a");
        var adminB = context(Role.ASSOCIATION_ADMIN, b, "admin-b");
        var vrbas = area("Vrbas", a);
        var sana = area("Sana", a);
        UUID daily = product(admin, "Dnevna", "20", DAY, null, vrbas);
        var marko = verify(operator, person(operator, "Marko", "Šarić"));
        var issued = issue(operator, marko, daily, TODAY, null, "D-1");
        String number = issued.number();

        // A permit for today is valid from its issue, in the areas of its coverage only.
        var valid = permits.check(caller("operator-a"), operator.getId(), " " + number + " ", vrbas.getId(), null);
        assertThat(valid.verdict()).isEqualTo(Verdict.VALID);
        assertThat(valid.coverage()).isEqualTo(Coverage.COVERED);
        assertThat(valid.message()).isEqualTo("Dozvola važi za izabrano područje i vrijeme.");
        assertThat(valid.bans()).isEmpty();
        assertThat(valid.area().name()).isEqualTo("Vrbas");
        assertThat(valid.at()).isEqualTo(valid.checkedAt());
        assertThat(valid.permit().state()).isEqualTo(State.VALID);
        assertThat(valid.permit().holder()).isEqualTo("Marko Šarić");
        assertThat(valid.permit().person().identityStatus()).isEqualTo(IdentityStatus.VERIFIED);
        assertThat(valid.permit().product().areas()).extracting(IssuedPermits.AreaView::name).containsExactly("Vrbas");
        var elsewhere = permits.check(caller("operator-a"), operator.getId(), number, sana.getId(), null);
        assertThat(elsewhere.verdict()).isEqualTo(Verdict.NOT_COVERED);
        assertThat(elsewhere.message()).isEqualTo("Dozvola ne pokriva izabrano područje „Sana”.");
        assertThat(permits.check(caller("operator-a"), operator.getId(), number, null, null).verdict()).isEqualTo(Verdict.VALID_AREA_NOT_CHOSEN);
        assertThat(permits.check(caller("operator-a"), operator.getId(), number, vrbas.getId(), issued.startsAt().minusSeconds(60)).verdict())
                .isEqualTo(Verdict.NOT_YET_VALID);
        assertThat(permits.check(caller("operator-a"), operator.getId(), number, vrbas.getId(), midnight(TODAY.plusDays(1))).verdict())
                .isEqualTo(Verdict.EXPIRED);
        assertThatThrownBy(() -> permits.check(caller("operator-a"), operator.getId(), "2026-12", null, null)).isInstanceOf(IllegalArgumentException.class);

        // KP-16: only the administrator of the issuer revokes, with a reason, once and for good.
        assertThatThrownBy(() -> permits.revoke(caller("operator-a"), operator.getId(), issued.id(), new Revoke("Greška")))
                .isInstanceOf(AccessDeniedException.class);
        assertThatThrownBy(() -> permits.revoke(caller("admin-a"), admin.getId(), issued.id(), new Revoke(" ")))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> permits.revoke(caller("admin-b"), adminB.getId(), issued.id(), new Revoke("Greška")))
                .isInstanceOf(EntityNotFoundException.class);
        var revoked = permits.revoke(caller("admin-a"), admin.getId(), issued.id(), new Revoke(" Pogrešno upisano ime "));
        assertThat(revoked.permit().state()).isEqualTo(State.REVOKED);
        assertThat(revoked.permit().revokedAt()).isNotNull();
        assertThat(revoked.revokedBy()).isEqualTo("admin-a");
        assertThat(revoked.revocationReason()).isEqualTo("Pogrešno upisano ime");
        assertThatThrownBy(() -> permits.revoke(caller("admin-a"), admin.getId(), issued.id(), new Revoke("Opet")))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("već opozvana");

        // The next check shows the revocation; a check of an earlier moment shows that the permit was valid then.
        var afterwards = permits.check(caller("operator-a"), operator.getId(), number, vrbas.getId(), null);
        assertThat(afterwards.verdict()).isEqualTo(Verdict.REVOKED);
        assertThat(afterwards.message()).startsWith("Dozvola je opozvana ").endsWith("Razlog: Pogrešno upisano ime");
        assertThat(afterwards.revokedBy()).isEqualTo("admin-a");
        var earlier = permits.check(caller("operator-a"), operator.getId(), number, vrbas.getId(), issued.startsAt());
        assertThat(earlier.verdict()).isEqualTo(Verdict.VALID);
        assertThat(earlier.permit().state()).isEqualTo(State.REVOKED);
        assertThat(earlier.message()).contains("kasnije opozvana");

        // The request keeps its permit, shown as revoked.
        var request = requests.get(caller("operator-a"), operator.getId(), issued.requestId());
        assertThat(request.permit().revokedAt()).isEqualTo(revoked.permit().revokedAt());
        assertThat(request.permit().revocationReason()).isEqualTo("Pogrešno upisano ime");
        assertThat(request.request().permitRevoked()).isTrue();

        // DOZ-09 and DOZ-12: a revoked permit no longer keeps a new one of the same product from the person.
        var replacement = issue(operator, marko, daily, TODAY, null, "D-2");
        assertThat(Integer.parseInt(replacement.number().substring(5))).isEqualTo(Integer.parseInt(number.substring(5)) + 1);
        assertThat(permits.check(caller("operator-a"), operator.getId(), replacement.number(), vrbas.getId(), null).verdict()).isEqualTo(Verdict.VALID);

        assertThat(permits.list(caller("operator-a"), operator.getId(), "", State.REVOKED, 0).items()).extracting(PermitView::number).containsExactly(number);
        assertThat(permits.list(caller("operator-a"), operator.getId(), "", State.VALID, 0).items()).extracting(PermitView::number)
                .containsExactly(replacement.number());
        assertThat(permits.list(caller("operator-a"), operator.getId(), "saric", null, 0).items()).extracting(PermitView::number)
                .containsExactly(replacement.number(), number);
        assertThat(permits.list(caller("operator-a"), operator.getId(), number, null, 0).items()).extracting(PermitView::number).containsExactly(number);
        assertThat(permits.list(caller("operator-a"), operator.getId(), "ana", null, 0).items()).isEmpty();
        assertThat(permits.areas(caller("operator-a"), operator.getId())).extracting(IssuedPermits.AreaView::name).containsExactly("Sana", "Vrbas");

        // Another association and an unknown number see nothing; a warden without an assigned area checks nothing.
        assertThatThrownBy(() -> permits.check(caller("admin-b"), adminB.getId(), number, null, null)).isInstanceOf(EntityNotFoundException.class);
        assertThatThrownBy(() -> permits.get(caller("admin-b"), adminB.getId(), issued.id())).isInstanceOf(EntityNotFoundException.class);
        assertThatThrownBy(() -> permits.check(caller("admin-b"), adminB.getId(), replacement.number(), vrbas.getId(), null))
                .isInstanceOf(EntityNotFoundException.class);
        assertThat(permits.list(caller("admin-b"), adminB.getId(), "", null, 0).items()).isEmpty();
        assertThatThrownBy(() -> permits.check(caller("warden-a"), warden.getId(), number, vrbas.getId(), null)).isInstanceOf(AccessDeniedException.class);
        assertThatThrownBy(() -> permits.list(caller("warden-a"), warden.getId(), "", null, 0)).isInstanceOf(AccessDeniedException.class);
        assertThatThrownBy(() -> permits.check(caller("operator-a"), operator.getId(), "2099-999999", null, null)).isInstanceOf(EntityNotFoundException.class);
        assertThatThrownBy(() -> permits.check(caller("operator-a"), operator.getId(), number, UUID.randomUUID(), null)).isInstanceOf(EntityNotFoundException.class);
    }

    @Test
    void checkNamesBansAndTheTimeOfThePermitAndAnEndedPermitIsNotRevoked() {
        var a = organization("Udruženje A");
        var admin = context(Role.ASSOCIATION_ADMIN, a, "admin-a");
        var operator = context(Role.OPERATOR, a, "operator-a");
        var vrbas = area("Vrbas", a);
        UUID weekly = product(admin, "Sedmodnevna", "15", DATE_RANGE, 7, vrbas);
        var ana = verify(operator, person(operator, "Ana", "Marić"));
        var later = issue(operator, ana, weekly, TODAY.plusDays(2), TODAY.plusDays(3), "D-1");
        Instant secondDay = midnight(TODAY.plusDays(3)).plus(12, ChronoUnit.HOURS);

        var upcoming = permits.check(caller("operator-a"), operator.getId(), later.number(), vrbas.getId(), null);
        assertThat(upcoming.verdict()).isEqualTo(Verdict.NOT_YET_VALID);
        assertThat(upcoming.permit().state()).isEqualTo(State.UPCOMING);
        assertThat(upcoming.message()).startsWith("Dozvola još ne važi. Važi od ");
        assertThat(permits.check(caller("operator-a"), operator.getId(), later.number(), vrbas.getId(), secondDay).verdict()).isEqualTo(Verdict.VALID);

        // A ban published after the permit was issued does not revoke it, but the check at the location names it (POD-06).
        bans.publish(caller("admin-a"), admin.getId(), new FishingBanRegister.Publish(vrbas.getId(), TODAY.plusDays(3), TODAY.plusDays(3), "Mrijest mladice"));
        var banned = permits.check(caller("operator-a"), operator.getId(), later.number(), vrbas.getId(), secondDay);
        assertThat(banned.verdict()).isEqualTo(Verdict.FISHING_BANNED);
        assertThat(banned.message()).startsWith("Ribolov je zabranjen na ovoj lokaciji. Zabrana na području „Vrbas” važi od ").endsWith("Razlog: Mrijest mladice");
        assertThat(banned.bans()).singleElement().satisfies(ban -> {
            assertThat(ban.from()).isEqualTo(midnight(TODAY.plusDays(3)));
            assertThat(ban.until()).isEqualTo(midnight(TODAY.plusDays(4)));
        });
        var anywhere = permits.check(caller("operator-a"), operator.getId(), later.number(), null, secondDay);
        assertThat(anywhere.verdict()).isEqualTo(Verdict.VALID_AREA_NOT_CHOSEN);
        assertThat(anywhere.bans()).hasSize(1);
        assertThat(permits.check(caller("operator-a"), operator.getId(), later.number(), vrbas.getId(), secondDay.minus(1, ChronoUnit.DAYS)).verdict())
                .isEqualTo(Verdict.VALID);
        assertThat(permits.list(caller("admin-a"), admin.getId(), "", State.UPCOMING, 0).items()).extracting(PermitView::number).containsExactly(later.number());

        // A permit that has not started is revoked as well, and is then never valid.
        permits.revoke(caller("admin-a"), admin.getId(), later.id(), new Revoke("Pogrešan proizvod"));
        assertThat(permits.check(caller("operator-a"), operator.getId(), later.number(), vrbas.getId(), secondDay.minus(1, ChronoUnit.DAYS)).verdict())
                .isEqualTo(Verdict.REVOKED);

        // An ended permit stays as it was.
        var ended = issue(operator, ana, weekly, TODAY.plusDays(5), TODAY.plusDays(5), "D-2");
        em.createNativeQuery("update permits.permit set starts_at = ?, ends_at = ?, issued_at = ? where id = ?")
                .setParameter(1, midnight(TODAY.minusDays(3))).setParameter(2, midnight(TODAY.minusDays(2)))
                .setParameter(3, midnight(TODAY.minusDays(4))).setParameter(4, ended.id()).executeUpdate();
        em.clear();
        assertThat(permits.check(caller("operator-a"), operator.getId(), ended.number(), vrbas.getId(), null).verdict()).isEqualTo(Verdict.EXPIRED);
        assertThat(permits.list(caller("admin-a"), admin.getId(), "", State.EXPIRED, 0).items()).extracting(PermitView::number).containsExactly(ended.number());
        assertThatThrownBy(() -> permits.revoke(caller("admin-a"), admin.getId(), ended.id(), new Revoke("Kasno")))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("istekla");
    }

    @Test
    void wardenChecksByNumberInItsOwnAreasAndOnlyForNow() throws Exception {
        var a = organization("Udruženje A");
        var b = organization("Udruženje B");
        var admin = context(Role.ASSOCIATION_ADMIN, a, "admin-a");
        var operator = context(Role.OPERATOR, a, "operator-a");
        var warden = context(Role.WARDEN, a, "warden-a");
        var wardenB = context(Role.WARDEN, b, "warden-b");
        var vrbas = area("Vrbas", a);
        var sana = area("Sana", a);
        var una = area("Una", a);
        var drina = area("Drina", b);
        assign(warden, vrbas);
        assign(warden, sana);
        assign(wardenB, drina);
        UUID daily = product(admin, "Dnevna", "20", DAY, null, vrbas, una);
        var marko = verify(operator, person(operator, "Marko", "Šarić"));
        var issued = issue(operator, marko, daily, TODAY, null, "D-1");

        // PRO-01: in its own area the warden sees the verdict, the holder for identification and the whole coverage.
        var valid = permits.check(caller("warden-a"), warden.getId(), issued.number(), vrbas.getId(), null);
        assertThat(valid.verdict()).isEqualTo(Verdict.VALID);
        assertThat(valid.at()).isEqualTo(valid.checkedAt());
        assertThat(valid.permit().holder()).isEqualTo("Marko Šarić");
        assertThat(valid.permit().person().birthDate()).isEqualTo(LocalDate.of(1990, 5, 17));
        assertThat(valid.permit().product().areas()).extracting(IssuedPermits.AreaView::name).containsExactly("Una", "Vrbas");
        assertThat(permits.check(caller("warden-a"), warden.getId(), issued.number(), sana.getId(), null).verdict()).isEqualTo(Verdict.NOT_COVERED);

        // PRO-02: only in an area assigned to the warden, chosen, and for the moment of the check.
        assertThatThrownBy(() -> permits.check(caller("warden-a"), warden.getId(), issued.number(), una.getId(), null))
                .isInstanceOf(AccessDeniedException.class).hasMessageContaining("nije dodijeljeno");
        assertThatThrownBy(() -> permits.check(caller("warden-a"), warden.getId(), issued.number(), null, null))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("Izaberite područje");
        assertThatThrownBy(() -> permits.check(caller("warden-a"), warden.getId(), issued.number(), vrbas.getId(), issued.startsAt()))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("trenutak provjere");
        assertThatThrownBy(() -> permits.check(caller("warden-b"), wardenB.getId(), issued.number(), drina.getId(), null))
                .isInstanceOf(EntityNotFoundException.class);
        // The register, the details and the revocation stay with the staff.
        assertThatThrownBy(() -> permits.get(caller("warden-a"), warden.getId(), issued.id())).isInstanceOf(AccessDeniedException.class);
        assertThatThrownBy(() -> permits.areas(caller("warden-a"), warden.getId())).isInstanceOf(AccessDeniedException.class);
        assertThatThrownBy(() -> permits.revoke(caller("warden-a"), warden.getId(), issued.id(), new Revoke("Na vodi")))
                .isInstanceOf(AccessDeniedException.class);

        // A ban in the area is named; a revocation shows its reason, without the staff member who made it.
        bans.publish(caller("admin-a"), admin.getId(), new FishingBanRegister.Publish(vrbas.getId(), TODAY, TODAY, "Mrijest mladice"));
        var banned = permits.check(caller("warden-a"), warden.getId(), issued.number(), vrbas.getId(), null);
        assertThat(banned.verdict()).isEqualTo(Verdict.FISHING_BANNED);
        assertThat(banned.bans()).singleElement().satisfies(ban -> assertThat(ban.reason()).isEqualTo("Mrijest mladice"));
        permits.revoke(caller("admin-a"), admin.getId(), issued.id(), new Revoke("Ribolov bez dozvole za čamac"));
        var revoked = permits.check(caller("warden-a"), warden.getId(), issued.number(), vrbas.getId(), null);
        assertThat(revoked.verdict()).isEqualTo(Verdict.REVOKED);
        assertThat(revoked.revocationReason()).isEqualTo("Ribolov bez dozvole za čamac");
        assertThat(revoked.revokedBy()).isNull();

        mvc.perform(get("/api/v1/permits/check").param("number", issued.number()).param("areaId", vrbas.getId().toString())
                        .header("X-Access-Context", warden.getId()).with(login("warden-a")))
                .andExpect(status().isOk()).andExpect(jsonPath("$.verdict").value("REVOKED"))
                .andExpect(jsonPath("$.revokedBy").value(org.hamcrest.Matchers.nullValue()))
                .andExpect(header().string("Cache-Control", "no-store"));
        mvc.perform(get("/api/v1/permits/check").param("number", issued.number()).param("areaId", una.getId().toString())
                .header("X-Access-Context", warden.getId()).with(login("warden-a"))).andExpect(status().isForbidden());
        mvc.perform(get("/api/v1/permits/check").param("number", issued.number()).param("areaId", vrbas.getId().toString())
                .param("at", issued.startsAt().toString()).header("X-Access-Context", warden.getId()).with(login("warden-a")))
                .andExpect(status().isBadRequest());
        mvc.perform(get("/api/v1/permits").header("X-Access-Context", warden.getId()).with(login("warden-a"))).andExpect(status().isForbidden());
    }

    @Test
    void anglerSeesOnlyTheirOwnPermitsWithTheBansAhead() throws Exception {
        var a = organization("Udruženje A");
        var admin = context(Role.ASSOCIATION_ADMIN, a, "admin-a");
        var operator = context(Role.OPERATOR, a, "operator-a");
        var vrbas = area("Vrbas", a);
        var una = area("Una", a);
        UUID daily = product(admin, "Dnevna", "20", DAY, null, vrbas, una);
        UUID weekly = product(admin, "Sedmodnevna", "15", DATE_RANGE, 7, vrbas);
        var marko = verify(operator, person(operator, "Marko", "Šarić"));
        var ana = verify(operator, person(operator, "Ana", "Marić"));
        var today = issue(operator, marko, daily, TODAY, null, "D-1");
        var later = issue(operator, marko, weekly, TODAY.plusDays(2), TODAY.plusDays(3), "D-2");
        issue(operator, ana, daily, TODAY, null, "D-3");
        var angler = context(Role.ANGLER, null, "angler-marko");
        var unlinked = context(Role.ANGLER, null, "angler-other");

        // Until the account represents a person, the portal shows no permits.
        var before = portal.overview(angler("angler-marko"), angler.getId());
        assertThat(before.holder()).isNull();
        assertThat(before.permits()).isEmpty();

        var link = new PersonAccount(marko, angler.getUser(), Instant.now());
        em.persist(link);
        bans.publish(caller("admin-a"), admin.getId(), new FishingBanRegister.Publish(vrbas.getId(), TODAY.plusDays(3), TODAY.plusDays(3), "Mrijest mladice"));
        marko.updateIdentity("Marko", "Šarić-Ilić", marko.getBirthDate(), TODAY);
        em.flush();
        verify(operator, marko);
        var replacement = permits.replace(caller("admin-a"), admin.getId(), today.id(), new IssuedPermits.Replace("Ispravka prezimena"));

        // DOZ-13: the angler's own permits, the latest issued first, with the issuer, the terms and the bans still ahead.
        var overview = portal.overview(angler("angler-marko"), angler.getId());
        assertThat(overview.holder().lastName()).isEqualTo("Šarić-Ilić");
        assertThat(overview.holder().birthDate()).isEqualTo(LocalDate.of(1990, 5, 17));
        assertThat(overview.permits()).extracting(own -> own.permit().number())
                .containsExactly(replacement.permit().number(), later.number(), today.number());
        var current = overview.permits().get(0);
        assertThat(current.permit().state()).isEqualTo(State.VALID);
        assertThat(current.permit().holder()).isEqualTo("Marko Šarić-Ilić");
        assertThat(current.permit().product().areas()).extracting(IssuedPermits.AreaView::name).containsExactly("Una", "Vrbas");
        assertThat(current.issuer()).isEqualTo("Udruženje A");
        assertThat(current.terms()).isEqualTo("Ribolov s obale.");
        assertThat(current.replaces().number()).isEqualTo(today.number());
        assertThat(current.bans()).isEmpty();
        var upcoming = overview.permits().get(1);
        assertThat(upcoming.permit().state()).isEqualTo(State.UPCOMING);
        assertThat(upcoming.bans()).singleElement().satisfies(ban -> {
            assertThat(ban.area().name()).isEqualTo("Vrbas");
            assertThat(ban.reason()).isEqualTo("Mrijest mladice");
        });
        var replaced = overview.permits().get(2);
        assertThat(replaced.permit().state()).isEqualTo(State.REVOKED);
        assertThat(replaced.permit().holder()).isEqualTo("Marko Šarić");
        assertThat(replaced.revocationReason()).isEqualTo("Ispravka prezimena");
        assertThat(replaced.replacedBy().number()).isEqualTo(replacement.permit().number());
        assertThat(replaced.bans()).isEmpty();

        // Another account, the role of another account and a role in an association see none of it.
        assertThat(portal.overview(angler("angler-other"), unlinked.getId()).permits()).isEmpty();
        assertThatThrownBy(() -> portal.overview(angler("angler-other"), angler.getId())).isInstanceOf(AccessDeniedException.class);
        assertThatThrownBy(() -> portal.overview(angler("operator-a"), operator.getId())).isInstanceOf(AccessDeniedException.class);

        mvc.perform(get("/api/v1/portal/permits").header("X-Access-Context", angler.getId()).with(login("angler-marko")))
                .andExpect(status().isOk()).andExpect(jsonPath("$.holder.firstName").value("Marko"))
                .andExpect(jsonPath("$.permits.length()").value(3))
                .andExpect(jsonPath("$.permits[0].permit.number").value(replacement.permit().number()))
                .andExpect(jsonPath("$.permits[2].revocationReason").value("Ispravka prezimena"))
                .andExpect(jsonPath("$.permits[2].revokedBy").doesNotExist())
                .andExpect(header().string("Cache-Control", "no-store"));
        mvc.perform(get("/api/v1/portal/permits").header("X-Access-Context", operator.getId()).with(login("operator-a")))
                .andExpect(status().isForbidden());
        mvc.perform(get("/api/v1/portal/permits").with(login("angler-marko"))).andExpect(status().isBadRequest());

        // An ended link no longer shows the person's permits.
        link.end(Instant.now());
        em.flush();
        var after = portal.overview(angler("angler-marko"), angler.getId());
        assertThat(after.holder()).isNull();
        assertThat(after.permits()).isEmpty();
    }

    @Test
    void httpChecksWithoutChangesAndRevokesWithCsrf() throws Exception {
        var a = organization("Udruženje A");
        var admin = context(Role.ASSOCIATION_ADMIN, a, "admin-a");
        var operator = context(Role.OPERATOR, a, "operator-a");
        var vrbas = area("Vrbas", a);
        UUID daily = product(admin, "Dnevna", "20", DAY, null, vrbas);
        var issued = issue(operator, verify(operator, person(operator, "Marko", "Šarić")), daily, TODAY.plusDays(1), null, "D-1");

        mvc.perform(get("/api/v1/permits/check").param("number", issued.number()).param("areaId", vrbas.getId().toString())
                        .param("at", midnight(TODAY.plusDays(1)).plus(8, ChronoUnit.HOURS).toString())
                        .header("X-Access-Context", operator.getId()).with(login("operator-a")))
                .andExpect(status().isOk()).andExpect(jsonPath("$.verdict").value("VALID")).andExpect(jsonPath("$.coverage").value("COVERED"))
                .andExpect(jsonPath("$.permit.holder").value("Marko Šarić")).andExpect(jsonPath("$.permit.state").value("UPCOMING"))
                .andExpect(header().string("Cache-Control", "no-store"));
        for (var invalid : new String[][] {{"number", "12345"}, {"at", "sutra"}, {"areaId", "Vrbas"}})
            mvc.perform(get("/api/v1/permits/check").param("number", issued.number()).param(invalid[0], invalid[1])
                    .header("X-Access-Context", operator.getId()).with(login("operator-a"))).andExpect(status().isBadRequest());
        mvc.perform(get("/api/v1/permits/check").header("X-Access-Context", operator.getId()).with(login("operator-a"))).andExpect(status().isBadRequest());
        mvc.perform(get("/api/v1/permits/check").param("number", "2099-999999").header("X-Access-Context", operator.getId()).with(login("operator-a")))
                .andExpect(status().isNotFound());
        mvc.perform(get("/api/v1/permits/areas").header("X-Access-Context", operator.getId()).with(login("operator-a")))
                .andExpect(status().isOk()).andExpect(jsonPath("$[0].name").value("Vrbas"));
        mvc.perform(get("/api/v1/permits/" + UUID.randomUUID()).header("X-Access-Context", operator.getId()).with(login("operator-a")))
                .andExpect(status().isNotFound());

        String revocation = "/api/v1/permits/" + issued.id() + "/revocation";
        mvc.perform(post(revocation).header("X-Access-Context", admin.getId()).with(login("admin-a"))
                .contentType("application/json").content("{\"reason\":\"Greška\"}")).andExpect(status().isForbidden());
        mvc.perform(post(revocation).header("X-Access-Context", operator.getId()).with(csrf()).with(login("operator-a"))
                .contentType("application/json").content("{\"reason\":\"Greška\"}")).andExpect(status().isForbidden());
        mvc.perform(post(revocation).header("X-Access-Context", admin.getId()).with(csrf()).with(login("admin-a"))
                .contentType("application/json").content("{\"reason\":\"\"}")).andExpect(status().isBadRequest());
        mvc.perform(post(revocation).header("X-Access-Context", admin.getId()).with(csrf()).with(login("admin-a"))
                        .contentType("application/json").content("{\"reason\":\"Pogrešan proizvod\"}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.permit.state").value("REVOKED")).andExpect(jsonPath("$.revokedBy").value("admin-a"))
                .andExpect(jsonPath("$.requestId").value(issued.requestId().toString()));
        mvc.perform(post(revocation).header("X-Access-Context", admin.getId()).with(csrf()).with(login("admin-a"))
                .contentType("application/json").content("{\"reason\":\"Opet\"}")).andExpect(status().isConflict());
        String id = read(mvc.perform(get("/api/v1/permits").param("state", "REVOKED").param("search", issued.number().substring(0, 7))
                        .header("X-Access-Context", operator.getId()).with(login("operator-a")))
                .andExpect(status().isOk()).andExpect(jsonPath("$.items[0].number").value(issued.number())).andExpect(jsonPath("$.hasNext").value(false))
                .andReturn(), "$.items[0].id");
        assertThat(id).isEqualTo(issued.id().toString());
        mvc.perform(get("/api/v1/permits").param("state", "ACTIVE").header("X-Access-Context", operator.getId()).with(login("operator-a")))
                .andExpect(status().isBadRequest());
        mvc.perform(get("/api/v1/permit-requests/" + issued.requestId()).header("X-Access-Context", operator.getId()).with(login("operator-a")))
                .andExpect(status().isOk()).andExpect(jsonPath("$.request.permitRevoked").value(true))
                .andExpect(jsonPath("$.permit.revocationReason").value("Pogrešan proizvod"));
    }

    /** The permit of a paid request; {@code lastDay} only for a range of days. */
    private record Issued(UUID id, UUID requestId, String number, Instant startsAt) {}
    private Issued issue(RoleAssignment operator, Person person, UUID product, LocalDate firstDay, LocalDate lastDay, String receipt) {
        var entered = requests.create(caller("operator-a"), operator.getId(), new Submit(person.getId(), product, firstDay, lastDay));
        UUID id = entered.request().id();
        requests.approve(caller("operator-a"), operator.getId(), id, new PermitRequests.Confirm(entered.request().version()));
        requests.pay(caller("operator-a"), operator.getId(), id, UUID.randomUUID(), new RecordPayment(CASH, entered.request().amount(), TODAY, receipt, null));
        var permit = requests.issue(caller("operator-a"), operator.getId(), id).permit();
        return new Issued(permit.id(), id, permit.number(), permit.startsAt());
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
    /** An open-ended territorial authorization of the warden, in effect already, written as the access module keeps it. */
    private void assign(RoleAssignment warden, FishingArea area) {
        em.createNativeQuery("insert into access.territorial_authorization(id, version, assignment_id, area_id, valid_from) values (?, 0, ?, ?, ?)")
                .setParameter(1, UUID.randomUUID()).setParameter(2, warden.getId()).setParameter(3, area.getId())
                .setParameter(4, Instant.now().minusSeconds(30)).executeUpdate();
    }
    private static Instant midnight(LocalDate day) { return day.atStartOfDay(ZONE).toInstant(); }
    private String read(MvcResult result, String path) throws Exception {
        return com.jayway.jsonpath.JsonPath.read(result.getResponse().getContentAsString(StandardCharsets.UTF_8), path);
    }
    private RequestPostProcessor login(String subject) { return oidcLogin().idToken(t -> t.subject(subject).claim("iss", ISSUER)); }
    private OperationalAccess.Caller caller(String subject) { return new OperationalAccess.Caller(ISSUER, subject); }
    private PortalAccounts.Caller angler(String subject) { return new PortalAccounts.Caller(ISSUER, subject, null, false, null); }
    private Organization organization(String name) { var o = new Organization(name, OrganizationType.ASSOCIATION, null, null); em.persist(o); return o; }
    private RoleAssignment context(Role role, Organization organization, String subject) {
        var user = new ApplicationUser(ISSUER, subject);
        user.updateProfile(subject, true);
        em.persist(user);
        var grant = new RoleAssignment(user, role, organization, Instant.now().minusSeconds(60), null);
        em.persist(grant); em.flush(); return grant;
    }
}
