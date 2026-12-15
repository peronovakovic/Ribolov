package ba.ribolov.fieldwork.internal;

import ba.ribolov.access.api.OperationalAccess;
import ba.ribolov.access.api.Role;
import ba.ribolov.access.model.ApplicationUser;
import ba.ribolov.access.model.RoleAssignment;
import ba.ribolov.access.model.TerritorialAuthorization;
import ba.ribolov.billing.api.PermitCharges.RecordPayment;
import ba.ribolov.fieldwork.internal.application.InspectionRegister;
import ba.ribolov.fieldwork.internal.application.InspectionRegister.InspectionView;
import ba.ribolov.fieldwork.internal.application.InspectionRegister.Save;
import ba.ribolov.fieldwork.internal.application.InspectionRegister.Supplement;
import ba.ribolov.fieldwork.internal.domain.Inspection.Finding;
import ba.ribolov.fieldwork.internal.domain.Inspection.Irregularity;
import ba.ribolov.fieldwork.internal.domain.Inspection.LocationMethod;
import ba.ribolov.fieldwork.internal.domain.InspectionSupplement.Kind;
import ba.ribolov.organizations.model.Organization;
import ba.ribolov.organizations.model.OrganizationType;
import ba.ribolov.people.model.IdentityVerification;
import ba.ribolov.people.model.Person;
import ba.ribolov.people.model.PersonRegistration;
import ba.ribolov.people.model.VerificationMethod;
import ba.ribolov.permits.api.PermitChecks.Verdict;
import ba.ribolov.permits.internal.application.IssuedPermits;
import ba.ribolov.permits.internal.application.PermitCatalog;
import ba.ribolov.permits.internal.application.PermitCatalog.Confirm;
import ba.ribolov.permits.internal.application.PermitCatalog.Draft;
import ba.ribolov.permits.internal.application.PermitRequests;
import ba.ribolov.permits.internal.application.PermitRequests.Submit;
import ba.ribolov.waters.model.AreaJurisdiction;
import ba.ribolov.waters.model.FishingArea;
import jakarta.persistence.EntityManager;
import jakarta.persistence.EntityNotFoundException;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.Arrays;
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
import static ba.ribolov.billing.model.Payment.Method.CASH;
import static ba.ribolov.fieldwork.internal.domain.Inspection.Document.*;
import static ba.ribolov.fieldwork.internal.domain.Inspection.Finding.*;
import static ba.ribolov.fieldwork.internal.domain.Inspection.NumberSource.*;
import static ba.ribolov.permits.internal.domain.ProductVersion.Duration.DAY;
import static ba.ribolov.permits.internal.domain.ProductVersion.Purpose.STANDARD;
import static org.assertj.core.api.Assertions.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest
@ActiveProfiles("test")
@AutoConfigureMockMvc
@Transactional
class InspectionTests {
    private static final String ISSUER = "https://identity.example.test";
    private static final ZoneId ZONE = ZoneId.of("Europe/Sarajevo");
    private static final LocalDate TODAY = LocalDate.now(ZONE);
    private static final String UNKNOWN = "2099-999999";
    @Autowired EntityManager em;
    @Autowired PermitCatalog catalog;
    @Autowired PermitRequests requests;
    @Autowired IssuedPermits permits;
    @Autowired InspectionRegister inspections;
    @Autowired MockMvc mvc;
    private RoleAssignment admin, operator, warden, colleague, adminB, wardenB;
    private FishingArea vrbas, una, drina;
    private String number;
    private UUID permitId;

    @BeforeEach
    void fixtures() {
        var a = organization("Udruženje A");
        var b = organization("Udruženje B");
        admin = context(Role.ASSOCIATION_ADMIN, a, "admin-a");
        operator = context(Role.OPERATOR, a, "operator-a");
        warden = context(Role.WARDEN, a, "warden-a");
        colleague = context(Role.WARDEN, a, "colleague-a");
        adminB = context(Role.ASSOCIATION_ADMIN, b, "admin-b");
        wardenB = context(Role.WARDEN, b, "warden-b");
        vrbas = area("Vrbas", a);
        una = area("Una", a);
        drina = area("Drina", b);
        assign(warden, vrbas);
        assign(colleague, vrbas);
        assign(wardenB, drina);
        var created = catalog.create(caller("admin-a"), admin.getId(), new Draft(null, "Dnevna", STANDARD, false, "20", null, DAY, null, TODAY, null,
                null, Arrays.asList(vrbas.getId())));
        catalog.publish(caller("admin-a"), admin.getId(), created.id(), new Confirm(created.versions().get(0).version()));
        var marko = new Person("Marko", "Šarić", LocalDate.of(1990, 5, 17), "BA", null, null, TODAY);
        em.persist(marko);
        em.persist(new PersonRegistration(marko, operator, Instant.now()));
        em.persist(new IdentityVerification(marko, operator, VerificationMethod.ID_CARD, null, Instant.now()));
        em.flush();
        var entered = requests.create(caller("operator-a"), operator.getId(), new Submit(marko.getId(), created.id(), TODAY, null));
        UUID id = entered.request().id();
        requests.approve(caller("operator-a"), operator.getId(), id, new PermitRequests.Confirm(entered.request().version()));
        requests.pay(caller("operator-a"), operator.getId(), id, UUID.randomUUID(), new RecordPayment(CASH, "20", TODAY, "D-1", null));
        var permit = requests.issue(caller("operator-a"), operator.getId(), id).permit();
        number = permit.number();
        permitId = permit.id();
    }

    @Test
    void wardenSavesACheckedPermitOnceAndTheRecordKeepsWhatTheCheckShowed() {
        var check = permits.check(caller("warden-a"), warden.getId(), number, vrbas.getId(), null);
        assertThat(check.verdict()).isEqualTo(Verdict.VALID);
        var valid = permit(UUID.randomUUID(), check.checkedAt(), Verdict.VALID, NO_IRREGULARITY, null, null);

        // UI-03: a valid permit without an irregularity needs no words.
        var saved = inspections.save(caller("warden-a"), warden.getId(), valid);
        assertThat(saved.created()).isTrue();
        assertThat(saved.inspection()).satisfies(view -> {
            assertThat(view.id()).isEqualTo(valid.id());
            assertThat(view.inspector()).isEqualTo("warden-a");
            assertThat(view.area().name()).isEqualTo("Vrbas");
            assertThat(view.locationMethod()).isEqualTo(LocationMethod.MANUAL);
            assertThat(view.permit().id()).isEqualTo(permitId);
            assertThat(view.permit().holder()).isEqualTo("Marko Šarić");
            assertThat(view.number()).isEqualTo(number);
            assertThat(view.numberSource()).isEqualTo(QR);
            assertThat(view.verdict()).isEqualTo(Verdict.VALID);
            assertThat(view.checkedAt()).isEqualTo(check.checkedAt());
            assertThat(view.recordedAt()).isAfterOrEqualTo(check.checkedAt());
            assertThat(view.supplements()).isEmpty();
        });

        // SIN-02: sent again it is the same inspection; the same identifier with another content is a conflict.
        em.clear();
        var repeated = inspections.save(caller("warden-a"), warden.getId(), valid);
        assertThat(repeated.created()).isFalse();
        assertThat(repeated.inspection()).isEqualTo(saved.inspection());
        assertThatThrownBy(() -> inspections.save(caller("warden-a"), warden.getId(),
                permit(valid.id(), check.checkedAt(), Verdict.VALID, INCONCLUSIVE, null, "Bez ličnog dokumenta")))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("već sačuvana");
        assertThat(list("warden-a", warden)).hasSize(1);

        // A revocation after the check does not change what the warden saw, and a new check shows it.
        permits.revoke(caller("admin-a"), admin.getId(), permitId, new IssuedPermits.Revoke("Zapisnik 7/2026"));
        assertThat(inspections.save(caller("warden-a"), warden.getId(), permit(UUID.randomUUID(), check.checkedAt(), Verdict.VALID, NO_IRREGULARITY, null, null))
                .inspection().verdict()).isEqualTo(Verdict.VALID);
        var revoked = permits.check(caller("warden-a"), warden.getId(), number, vrbas.getId(), null);
        assertThatThrownBy(() -> save(permit(UUID.randomUUID(), revoked.checkedAt(), Verdict.VALID, NO_IRREGULARITY, null, null)))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("Rezultat provjere");
        assertThatThrownBy(() -> save(permit(UUID.randomUUID(), revoked.checkedAt(), Verdict.REVOKED, NO_IRREGULARITY, null, " ")))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("Objasnite nalaz");
        assertThat(save(permit(UUID.randomUUID(), revoked.checkedAt(), Verdict.REVOKED, IRREGULARITY, Irregularity.NO_VALID_PERMIT, " Pokazao opozvanu dozvolu "))
                .note()).isEqualTo("Pokazao opozvanu dozvolu");

        // The check behind an inspection is fresh and came from the server.
        assertThatThrownBy(() -> save(permit(UUID.randomUUID(), Instant.now().minusSeconds(3700), Verdict.VALID, NO_IRREGULARITY, null, null)))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("Ponovite provjeru");
        assertThatThrownBy(() -> save(permit(UUID.randomUUID(), Instant.now().plusSeconds(60), Verdict.VALID, NO_IRREGULARITY, null, null)))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> save(permit(UUID.randomUUID(), null, Verdict.VALID, NO_IRREGULARITY, null, null)))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("Prvo provjerite");
    }

    @Test
    void inspectionsWithoutAKnownPermitNameNoPersonAndAreExplained() {
        // KP-26 and KON-03: no permit shown, an old paper one, or a number that the association has not issued.
        var missing = save(new Save(UUID.randomUUID(), vrbas.getId(), NOT_PRESENTED, null, null, null, null, IRREGULARITY, Irregularity.NO_VALID_PERMIT,
                "Nije imao dozvolu kod sebe"));
        assertThat(missing.permit()).isNull();
        assertThat(missing.number()).isNull();
        assertThat(missing.verdict()).isNull();
        assertThat(missing.checkedAt()).isNull();
        var old = save(new Save(UUID.randomUUID(), vrbas.getId(), OLD_DOCUMENT, null, null, null, null, INCONCLUSIVE, null, "Papirna dozvola iz 2025."));
        assertThat(old.document()).isEqualTo(OLD_DOCUMENT);
        var unknown = save(new Save(UUID.randomUUID(), vrbas.getId(), UNKNOWN_NUMBER, " " + UNKNOWN + " ", TYPED, null, null, INCONCLUSIVE, null,
                "Broj nije u evidenciji"));
        assertThat(unknown.number()).isEqualTo(UNKNOWN);
        assertThat(unknown.permit()).isNull();
        assertThat(unknown.checkedAt()).isEqualTo(unknown.recordedAt());

        // Each of them needs an explanation, also without an irregularity.
        for (var finding : new Finding[]{NO_IRREGULARITY, INCONCLUSIVE})
            assertThatThrownBy(() -> save(new Save(UUID.randomUUID(), vrbas.getId(), NOT_PRESENTED, null, null, null, null, finding, null, null)))
                    .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> save(new Save(UUID.randomUUID(), vrbas.getId(), NOT_PRESENTED, null, null, null, null, IRREGULARITY, null, "Opis")))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("vrstu nepravilnosti");
        assertThatThrownBy(() -> save(new Save(UUID.randomUUID(), vrbas.getId(), NOT_PRESENTED, null, null, null, null, INCONCLUSIVE, Irregularity.OTHER, "Opis")))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> save(new Save(UUID.randomUUID(), vrbas.getId(), NOT_PRESENTED, UNKNOWN, TYPED, null, null, INCONCLUSIVE, null, "Opis")))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> save(new Save(UUID.randomUUID(), vrbas.getId(), UNKNOWN_NUMBER, "123", TYPED, null, null, INCONCLUSIVE, null, "Opis")))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("GGGG-NNNNNN");
        // A number that exists is checked first.
        assertThatThrownBy(() -> save(new Save(UUID.randomUUID(), vrbas.getId(), UNKNOWN_NUMBER, number, TYPED, null, null, INCONCLUSIVE, null, "Opis")))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("sada postoji");
        assertThat(list("warden-a", warden)).hasSize(3);
    }

    @Test
    void onlyTheWardenAndTheAdministratorOfTheAssociationSeeAndSupplementAnInspection() {
        var own = save(new Save(UUID.randomUUID(), vrbas.getId(), NOT_PRESENTED, null, null, null, null, IRREGULARITY, Irregularity.GEAR_OR_METHOD, "Mreža"));
        var other = inspections.save(caller("colleague-a"), colleague.getId(),
                new Save(UUID.randomUUID(), vrbas.getId(), OLD_DOCUMENT, null, null, null, null, INCONCLUSIVE, null, "Stara dozvola")).inspection();

        // A warden works only in an area assigned to it, and without one it reads nothing.
        assertThatThrownBy(() -> save(new Save(UUID.randomUUID(), una.getId(), NOT_PRESENTED, null, null, null, null, INCONCLUSIVE, null, "Opis")))
                .isInstanceOf(AccessDeniedException.class);
        assertThatThrownBy(() -> save(new Save(UUID.randomUUID(), null, NOT_PRESENTED, null, null, null, null, INCONCLUSIVE, null, "Opis")))
                .isInstanceOf(AccessDeniedException.class);
        var idle = context(Role.WARDEN, warden.getOrganization(), "idle-a");
        assertThatThrownBy(() -> inspections.list(caller("idle-a"), idle.getId(), null, 0)).isInstanceOf(AccessDeniedException.class);

        // Each warden sees its own, the administrator all of the association; an operator and another association none.
        assertThat(list("warden-a", warden)).extracting(InspectionView::id).containsExactly(own.id());
        assertThat(list("admin-a", admin)).extracting(InspectionView::id).containsExactly(other.id(), own.id());
        assertThat(inspections.list(caller("admin-a"), admin.getId(), IRREGULARITY, 0).items()).extracting(InspectionView::inspector).containsExactly("warden-a");
        assertThat(list("admin-b", adminB)).isEmpty();
        assertThatThrownBy(() -> inspections.list(caller("operator-a"), operator.getId(), null, 0)).isInstanceOf(AccessDeniedException.class);
        assertThatThrownBy(() -> inspections.save(caller("admin-a"), admin.getId(),
                new Save(UUID.randomUUID(), vrbas.getId(), NOT_PRESENTED, null, null, null, null, INCONCLUSIVE, null, "Opis")))
                .isInstanceOf(AccessDeniedException.class);

        // KON-04: a supplement joins the inspection and the finding stays.
        var correction = new Supplement(UUID.randomUUID(), " Dozvola je naknadno pokazana: " + number + " ");
        assertThat(inspections.supplement(caller("warden-a"), warden.getId(), own.id(), correction).created()).isTrue();
        assertThat(inspections.supplement(caller("warden-a"), warden.getId(), own.id(), correction).created()).isFalse();
        assertThatThrownBy(() -> inspections.supplement(caller("warden-a"), warden.getId(), own.id(), new Supplement(correction.id(), "Drugo")))
                .isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> inspections.supplement(caller("warden-a"), warden.getId(), own.id(), new Supplement(UUID.randomUUID(), " ")))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> inspections.supplement(caller("warden-a"), warden.getId(), other.id(), new Supplement(UUID.randomUUID(), "Tuđa")))
                .isInstanceOf(EntityNotFoundException.class);
        assertThatThrownBy(() -> inspections.supplement(caller("admin-b"), adminB.getId(), own.id(), new Supplement(UUID.randomUUID(), "Tuđa")))
                .isInstanceOf(EntityNotFoundException.class);
        assertThatThrownBy(() -> inspections.supplement(caller("operator-a"), operator.getId(), own.id(), new Supplement(UUID.randomUUID(), "Opis")))
                .isInstanceOf(AccessDeniedException.class);
        var noted = inspections.supplement(caller("admin-a"), admin.getId(), own.id(), new Supplement(UUID.randomUUID(), "Upozoren pismeno")).inspection();
        assertThat(noted.finding()).isEqualTo(IRREGULARITY);
        assertThat(noted.note()).isEqualTo("Mreža");
        assertThat(noted.supplements()).extracting(InspectionRegister.SupplementView::kind).containsExactly(Kind.SUPPLEMENT, Kind.ADMINISTRATIVE_NOTE);
        assertThat(noted.supplements()).extracting(InspectionRegister.SupplementView::author).containsExactly("warden-a", "admin-a");
        // The warden reads the note without the name of the staff account.
        assertThat(list("warden-a", warden).get(0).supplements()).extracting(InspectionRegister.SupplementView::author).containsOnlyNulls();
        assertThat(list("warden-a", warden).get(0).supplements()).extracting(InspectionRegister.SupplementView::text)
                .containsExactly("Dozvola je naknadno pokazana: " + number, "Upozoren pismeno");
    }

    @Test
    void httpSavesOnceWithCsrfAndOnlyForTheWarden() throws Exception {
        String check = mvc.perform(get("/api/v1/permits/check").param("number", number).param("areaId", vrbas.getId().toString())
                        .header("X-Access-Context", warden.getId()).with(login("warden-a")))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        String checkedAt = com.jayway.jsonpath.JsonPath.read(check, "$.checkedAt");
        UUID id = UUID.randomUUID();
        String body = """
                {"id":"%s","areaId":"%s","document":"PERMIT","number":"%s","numberSource":"QR","checkedAt":"%s","verdict":"VALID","finding":"NO_IRREGULARITY"}
                """.formatted(id, vrbas.getId(), number, checkedAt);
        mvc.perform(post("/api/v1/inspections").header("X-Access-Context", warden.getId()).with(login("warden-a")).contentType("application/json").content(body))
                .andExpect(status().isForbidden());
        mvc.perform(post("/api/v1/inspections").header("X-Access-Context", operator.getId()).with(csrf()).with(login("operator-a"))
                .contentType("application/json").content(body)).andExpect(status().isForbidden());
        mvc.perform(post("/api/v1/inspections").header("X-Access-Context", warden.getId()).with(csrf()).with(login("warden-a"))
                        .contentType("application/json").content(body))
                .andExpect(status().isCreated()).andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.id").value(id.toString())).andExpect(jsonPath("$.permit.number").value(number));
        mvc.perform(post("/api/v1/inspections").header("X-Access-Context", warden.getId()).with(csrf()).with(login("warden-a"))
                .contentType("application/json").content(body)).andExpect(status().isOk());
        mvc.perform(post("/api/v1/inspections").header("X-Access-Context", warden.getId()).with(csrf()).with(login("warden-a"))
                .contentType("application/json").content(body.replace("NO_IRREGULARITY", "CLEAN"))).andExpect(status().isBadRequest());
        mvc.perform(post("/api/v1/inspections/" + id + "/supplements").header("X-Access-Context", admin.getId()).with(csrf()).with(login("admin-a"))
                        .contentType("application/json").content("{\"id\":\"" + UUID.randomUUID() + "\",\"text\":\"Pregledano\"}"))
                .andExpect(status().isCreated()).andExpect(jsonPath("$.supplements[0].kind").value("ADMINISTRATIVE_NOTE"));
        mvc.perform(get("/api/v1/inspections").header("X-Access-Context", warden.getId()).with(login("warden-a")))
                .andExpect(status().isOk()).andExpect(jsonPath("$.items.length()").value(1)).andExpect(jsonPath("$.hasNext").value(false))
                .andExpect(jsonPath("$.items[0].supplements[0].author").value(org.hamcrest.Matchers.nullValue()));
        mvc.perform(get("/api/v1/inspections").with(login("warden-a"))).andExpect(status().isBadRequest());
        mvc.perform(get("/api/v1/inspections")).andExpect(status().isUnauthorized());
    }

    private Save permit(UUID id, Instant checkedAt, Verdict verdict, Finding finding, Irregularity irregularity, String note) {
        return new Save(id, vrbas.getId(), PERMIT, number, QR, checkedAt, verdict, finding, irregularity, note);
    }
    private InspectionView save(Save request) { return inspections.save(caller("warden-a"), warden.getId(), request).inspection(); }
    private java.util.List<InspectionView> list(String subject, RoleAssignment context) {
        return inspections.list(caller(subject), context.getId(), null, 0).items();
    }
    private FishingArea area(String name, Organization organization) {
        var area = new FishingArea(name);
        em.persist(area);
        em.persist(new AreaJurisdiction(area, organization, TODAY.minusYears(1).atStartOfDay(ZONE).toInstant(), null, "Rješenje 1/2026"));
        em.flush();
        return area;
    }
    private void assign(RoleAssignment warden, FishingArea area) {
        em.persist(new TerritorialAuthorization(warden, area, Instant.now().minusSeconds(30), null));
        em.flush();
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
