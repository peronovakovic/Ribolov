package ba.ribolov.permits.internal.application;

import ba.ribolov.access.api.OperationalAccess;
import ba.ribolov.access.api.Role;
import ba.ribolov.access.model.RoleAssignment;
import ba.ribolov.billing.api.PermitCharges;
import ba.ribolov.billing.model.Obligation;
import ba.ribolov.organizations.model.Organization;
import ba.ribolov.people.model.IdentityStatus;
import ba.ribolov.people.model.Person;
import ba.ribolov.permits.api.PermitChecks;
import ba.ribolov.permits.internal.domain.PermitRequest;
import ba.ribolov.permits.internal.domain.ProductVersion;
import ba.ribolov.permits.internal.domain.ProductVersion.Duration;
import ba.ribolov.permits.model.Permit;
import ba.ribolov.permits.model.Permit.State;
import ba.ribolov.rules.api.FishingBans;
import ba.ribolov.waters.model.FishingArea;
import jakarta.persistence.EntityManager;
import jakarta.persistence.EntityNotFoundException;
import jakarta.persistence.LockModeType;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * Permits issued by an association: their register, the check of a permit for a place and a moment (PRO-01, API-02),
 * revocation (DOZ-10, DOZ-11) and administrative replacement (DOZ-12). Staff of the issuer read and check its permits;
 * only its administrator revokes or replaces one. A warden of the issuer checks a permit by its number, in an area
 * assigned to it and for the moment of the check (PRO-02), and sees nothing else of the register.
 */
@Service
@Transactional
public class IssuedPermits implements PermitChecks {
    private static final Set<Role> STAFF = Set.of(Role.ASSOCIATION_ADMIN, Role.OPERATOR);
    private static final Set<Role> CHECKERS = Set.of(Role.ASSOCIATION_ADMIN, Role.OPERATOR, Role.WARDEN);
    private static final DateTimeFormatter MOMENT = DateTimeFormatter.ofPattern("dd.MM.yyyy. 'u' HH:mm").withZone(PermitRequest.BUSINESS_ZONE);
    private static final Pattern NUMBER = Pattern.compile("\\d{4}-\\d{6}");
    private static final int PAGE = 50;

    /** Whether the coverage of the permit includes the chosen area. */
    public enum Coverage { COVERED, NOT_COVERED, NOT_CHOSEN }

    public record AreaView(UUID id, String name) {}
    /** The person as kept now, for identification; the permit itself carries the holder's name at issue. */
    public record PersonView(UUID id, String firstName, String lastName, LocalDate birthDate, IdentityStatus identityStatus) {}
    /** The product version the permit was issued under, with its coverage. */
    public record ProductView(UUID id, UUID versionId, String name, Duration duration, List<AreaView> areas) {}
    /** {@code state} is the state now (DOZ-10); {@code holder} is the name at issue; the period is [startsAt, endsAt). */
    public record PermitView(UUID id, String number, State state, String holder, PersonView person, ProductView product,
                             Instant startsAt, Instant endsAt, String amount, Instant issuedAt, Instant revokedAt) {}
    /** A permit of the same chain of replacements. */
    public record PermitLink(UUID id, String number) {}
    /** {@code replaces} is the permit this one replaced, {@code replacedBy} the one that replaced it (DOZ-12). */
    public record Details(PermitView permit, UUID requestId, String issuedBy, String revokedBy, String revocationReason, String terms,
                          PermitLink replaces, PermitLink replacedBy) {}
    /** A full fishing ban in effect at the moment of the check; {@code until} is null while it lasts until further notice. */
    public record BanView(AreaView area, Instant from, Instant until, String reason) {}
    /**
     * PRO-01 and API-02, in separate parts: the document with its state now and its holder, the verdict for the chosen
     * area and moment with its explanation, the coverage, the bans in effect then, and the time of the server's data.
     * Without a chosen area the bans are those in the coverage of the permit.
     */
    public record Check(PermitView permit, String revokedBy, String revocationReason, Instant at, AreaView area, Verdict verdict,
                        String message, Coverage coverage, List<BanView> bans, Instant checkedAt) {}
    public record Revoke(String reason) {}
    public record Replace(String reason) {}
    public record Page<T>(List<T> items, int page, boolean hasNext) {}

    private final EntityManager em;
    private final OperationalAccess access;
    private final FishingBans bans;
    private final PermitCharges charges;
    private final PermitNumbers numbers;
    private final Clock clock;
    public IssuedPermits(EntityManager em, OperationalAccess access, FishingBans bans, PermitCharges charges, PermitNumbers numbers, Clock clock) {
        this.em = em; this.access = access; this.bans = bans; this.charges = charges; this.numbers = numbers; this.clock = clock;
    }

    /** Permits of the association, the latest issued first, by number or the holder's name, and by the state now. */
    @Transactional(readOnly = true)
    public Page<PermitView> list(OperationalAccess.Caller caller, UUID contextId, String search, State state, int page) {
        var context = access.require(caller, contextId, STAFF);
        if (page < 0 || page > 10000) throw new IllegalArgumentException("Neispravna stranica.");
        var now = now();
        String text = search == null ? "" : search.strip();
        // A search with a digit looks for a number; any other for the person's name, whatever the case and diacritics.
        boolean byNumber = text.chars().anyMatch(Character::isDigit);
        var terms = byNumber ? List.<String>of()
                : Arrays.stream(Person.normalize(text).split(" ")).filter(term -> !term.isEmpty()).limit(5).toList();
        var jpql = new StringBuilder("select p from Permit p join fetch p.person s join fetch p.productVersion where p.organization = :organization");
        if (byNumber) jpql.append(" and p.number like :number");
        for (int i = 0; i < terms.size(); i++) jpql.append(" and s.normalizedName like :term").append(i);
        if (state != null) jpql.append(switch (state) {
            case REVOKED -> " and p.revokedAt is not null";
            case UPCOMING -> " and p.revokedAt is null and p.startsAt > :now";
            case VALID -> " and p.revokedAt is null and p.startsAt <= :now and p.endsAt > :now";
            case EXPIRED -> " and p.revokedAt is null and p.endsAt <= :now";
        });
        var query = em.createQuery(jpql + " order by p.issuedAt desc, p.id", Permit.class)
                .setParameter("organization", context.getOrganization()).setFirstResult(page * PAGE).setMaxResults(PAGE + 1);
        if (byNumber) query.setParameter("number", text.replaceAll("[^0-9-]", "") + "%");
        for (int i = 0; i < terms.size(); i++) query.setParameter("term" + i, "%" + terms.get(i) + "%");
        if (state != null && state != State.REVOKED) query.setParameter("now", now);
        var found = query.getResultList();
        var shown = found.stream().limit(PAGE).toList();
        return new Page<>(views(shown, now), page, found.size() > PAGE);
    }

    @Transactional(readOnly = true)
    public Details get(OperationalAccess.Caller caller, UUID contextId, UUID id) {
        var context = access.require(caller, contextId, STAFF);
        return details(own(context, id, false), now());
    }

    /** Areas the association manages or has managed, for choosing where a permit is checked. */
    @Transactional(readOnly = true)
    public List<AreaView> areas(OperationalAccess.Caller caller, UUID contextId) {
        var context = access.require(caller, contextId, STAFF);
        return em.createQuery("select distinct a from AreaJurisdiction j join j.area a where j.organization = :organization", FishingArea.class)
                .setParameter("organization", context.getOrganization()).getResultList().stream()
                .sorted(Comparator.comparing(FishingArea::getName).thenComparing(FishingArea::getId)).map(IssuedPermits::area).toList();
    }

    /**
     * PRO-01 and API-02: checks a permit of the association, found by its number, for an area and a moment. Without a
     * moment the check is for now; without an area the location is not confirmed. A warden checks only in an area
     * assigned to it and only for now, and does not see who in the association revoked the permit.
     */
    @Transactional(readOnly = true)
    public Check check(OperationalAccess.Caller caller, UUID contextId, String number, UUID areaId, Instant at) {
        var scope = access.requireScope(caller, contextId, CHECKERS);
        var context = scope.assignment();
        boolean warden = context.getRole() == Role.WARDEN;
        String wanted = number(number);
        if (warden) {
            if (areaId == null) throw new IllegalArgumentException("Izaberite područje na kojem provjeravate dozvolu.");
            if (at != null) throw new IllegalArgumentException("Ribočuvar provjerava dozvolu za trenutak provjere.");
            if (!scope.areaIds().contains(areaId)) throw new AccessDeniedException("Ovo područje vam trenutno nije dodijeljeno za provjeru dozvola.");
        }
        // A permit of another association is reported exactly like a missing one.
        var permit = numbered(context.getOrganization(), wanted)
                .orElseThrow(() -> new EntityNotFoundException("Dozvola s tim brojem nije pronađena među dozvolama udruženja."));
        FishingArea area = null;
        if (areaId != null) area = em.createQuery("select distinct a from AreaJurisdiction j join j.area a where j.organization = :organization"
                        + " and a.id = :id", FishingArea.class)
                .setParameter("organization", context.getOrganization()).setParameter("id", areaId).getResultStream().findFirst()
                .orElseThrow(() -> new EntityNotFoundException("Područje nije dostupno."));
        var checkedAt = now();
        var moment = at == null ? checkedAt : at.truncatedTo(ChronoUnit.MICROS);
        var assessment = assess(permit, area, moment);
        var verdict = assessment.verdict();
        var inEffect = assessment.bans();
        String message = switch (verdict) {
            case REVOKED -> "Dozvola je opozvana " + MOMENT.format(permit.getRevokedAt()) + ". Razlog: " + permit.getRevocationReason();
            case NOT_YET_VALID -> "Dozvola još ne važi. Važi od " + MOMENT.format(permit.getStartsAt()) + " do " + MOMENT.format(permit.getEndsAt()) + ".";
            case EXPIRED -> "Dozvola je istekla " + MOMENT.format(permit.getEndsAt()) + ".";
            case NOT_COVERED -> "Dozvola ne pokriva izabrano područje „" + area.getName() + "”.";
            case FISHING_BANNED -> "Ribolov je zabranjen na ovoj lokaciji. " + banText(inEffect.get(0));
            case VALID -> "Dozvola važi za izabrano područje i vrijeme.";
            case VALID_AREA_NOT_CHOSEN -> "Dozvola je aktivna; važenje na lokaciji nije potvrđeno.";
        };
        // A permit revoked after the moment was valid then; the check still says that it is revoked now.
        if (verdict != Verdict.REVOKED && permit.getRevokedAt() != null)
            message += " Dozvola je kasnije opozvana, " + MOMENT.format(permit.getRevokedAt()) + ".";
        // The holder of a replaced permit has another document, which the check names (DOZ-12).
        var replacedBy = replacedBy(permit);
        if (replacedBy != null)
            message += (message.endsWith(".") ? "" : ".") + " Zamijenjena je dozvolom " + replacedBy.number() + ".";
        // Staff accounts of the association stay hidden from a warden, also by the row policies.
        return new Check(view(permit, checkedAt), warden ? null : name(permit.getRevokedBy()), permit.getRevocationReason(), moment,
                area == null ? null : area(area), verdict, message, assessment.coverage(), inEffect, checkedAt);
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY, readOnly = true)
    public Optional<Checked> checkAt(Organization issuer, String number, FishingArea area, Instant moment) {
        return numbered(issuer, number(number)).filter(permit -> !moment.isBefore(permit.getIssuedAt()))
                .map(permit -> new Checked(permit, assess(permit, area, moment).verdict()));
    }

    private record Assessment(Verdict verdict, Coverage coverage, List<BanView> bans) {}
    /** The outcome for the area, or for the coverage of the permit when no area was chosen, at the moment. */
    private Assessment assess(Permit permit, FishingArea area, Instant moment) {
        var coverageAreas = permit.getProductVersion().getAreas();
        var coverage = area == null ? Coverage.NOT_CHOSEN
                : coverageAreas.stream().anyMatch(item -> item.getId().equals(area.getId())) ? Coverage.COVERED : Coverage.NOT_COVERED;
        // Bans in effect at the moment in the chosen area, or anywhere in the coverage when no area was chosen.
        var inEffect = bans.blocking(area == null ? coverageAreas : List.of(area), moment, moment.plus(1, ChronoUnit.MICROS)).stream()
                .map(ban -> new BanView(new AreaView(ban.areaId(), ban.areaName()), ban.from(), ban.until(), ban.reason())).toList();
        var verdict = switch (permit.stateAt(moment)) {
            case REVOKED -> Verdict.REVOKED;
            case UPCOMING -> Verdict.NOT_YET_VALID;
            case EXPIRED -> Verdict.EXPIRED;
            case VALID -> coverage == Coverage.NOT_COVERED ? Verdict.NOT_COVERED : coverage == Coverage.NOT_CHOSEN ? Verdict.VALID_AREA_NOT_CHOSEN
                    : inEffect.isEmpty() ? Verdict.VALID : Verdict.FISHING_BANNED;
        };
        return new Assessment(verdict, coverage, inEffect);
    }
    private Optional<Permit> numbered(Organization issuer, String number) {
        return em.createQuery("select p from Permit p join fetch p.person join fetch p.productVersion where p.number = :number"
                        + " and p.organization = :organization", Permit.class)
                .setParameter("number", number).setParameter("organization", issuer).getResultStream().findFirst();
    }
    private static String number(String value) {
        String number = value == null ? "" : value.strip();
        if (!NUMBER.matcher(number).matches()) throw new IllegalArgumentException("Unesite broj dozvole u obliku GGGG-NNNNNN, na primjer 2026-000123.");
        return number;
    }

    /** DOZ-10 and DOZ-11: the administrator of the issuer revokes a permit that has not ended; it is never undone. */
    public Details revoke(OperationalAccess.Caller caller, UUID contextId, UUID id, Revoke request) {
        var context = access.require(caller, contextId, STAFF);
        if (context.getRole() != Role.ASSOCIATION_ADMIN) throw new AccessDeniedException("Dozvolu opoziva administrator udruženja.");
        if (request == null) throw new IllegalArgumentException("Unesite razlog opoziva.");
        // Locked, so that of two revocations at once the second one finds the permit revoked.
        var permit = own(context, id, true);
        permit.revoke(context, request.reason(), now());
        em.flush();
        return details(permit, now());
    }

    /**
     * DOZ-12 and KP-17: the administrator of the issuer replaces a permit that has not ended, after the holder's name was
     * corrected and the identity checked again in the register. In one step the permit is revoked and a new one is issued
     * on the same request and payment, under the corrected name and with a new number; nothing new is owed.
     */
    public Details replace(OperationalAccess.Caller caller, UUID contextId, UUID id, Replace request) {
        var context = access.require(caller, contextId, STAFF);
        if (context.getRole() != Role.ASSOCIATION_ADMIN) throw new AccessDeniedException("Dozvolu zamjenjuje administrator udruženja.");
        if (request == null) throw new IllegalArgumentException("Unesite razlog zamjene.");
        if (id == null) throw new IllegalArgumentException("Dozvola je obavezna.");
        // Locked in the order of the other steps on a request: the request, then the permit, then the obligation.
        UUID requestId = em.createQuery("select p.request.id from Permit p where p.id = :id and p.organization = :organization", UUID.class)
                .setParameter("id", id).setParameter("organization", context.getOrganization()).getResultStream().findFirst()
                .orElseThrow(() -> new EntityNotFoundException("Dozvola nije dostupna."));
        var owner = em.find(PermitRequest.class, requestId, LockModeType.PESSIMISTIC_WRITE);
        var permit = own(context, id, true);
        var now = now();
        if (permit.getRevokedAt() != null) throw new IllegalStateException("Dozvola je već opozvana. Zamjenjuje se dozvola koja važi ili tek počinje.");
        if (!now.isBefore(permit.getEndsAt())) throw new IllegalStateException("Dozvola je istekla, pa se više ne zamjenjuje.");
        var state = charges.lock(owner.getObligation());
        if (state != Obligation.State.SETTLED && state != Obligation.State.EXEMPTED)
            throw new IllegalStateException("Obaveza ove dozvole više nije plaćena ni oslobođena, pa se dozvola ne zamjenjuje.");
        if (charges.refunding(owner.getObligation()))
            throw new IllegalStateException("Za uplatu ove dozvole je zatražen ili izvršen povrat, pa se dozvola ne zamjenjuje.");
        var person = permit.getPerson();
        if (person.getIdentityStatus() != IdentityStatus.VERIFIED) throw new IllegalStateException("Identitet osobe nije provjeren. "
                + "Poslije ispravke imena identitet se ponovo provjerava u kartici „Osobe”, pa se dozvola zamjenjuje.");
        if (person.getFirstName().equals(permit.getHolderFirstName()) && person.getLastName().equals(permit.getHolderLastName()))
            throw new IllegalStateException("Ime i prezime u evidenciji su isti kao na dozvoli. Zamjena prenosi ispravljeno ime; "
                    + "prvo ispravite podatke osobe u kartici „Osobe”.");
        permit.revoke(context, request.reason(), now);
        // Written before the replacement, which may not overlap a permit in force.
        em.flush();
        var replacement = new Permit(permit, numbers.next(now), context, now);
        em.persist(replacement);
        em.flush();
        return details(replacement, now);
    }

    /** A permit of another association is reported exactly like a missing one. */
    private Permit own(RoleAssignment context, UUID id, boolean lock) {
        if (id == null) throw new IllegalArgumentException("Dozvola je obavezna.");
        var query = em.createQuery("select p from Permit p where p.id = :id and p.organization = :organization", Permit.class)
                .setParameter("id", id).setParameter("organization", context.getOrganization());
        if (lock) query.setLockMode(LockModeType.PESSIMISTIC_WRITE);
        return query.getResultStream().findFirst().orElseThrow(() -> new EntityNotFoundException("Dozvola nije dostupna."));
    }

    private List<PermitView> views(List<Permit> permits, Instant now) {
        if (permits.isEmpty()) return List.of();
        // Loads the coverage of all shown versions in one query.
        em.createQuery("select distinct v from ProductVersion v left join fetch v.areas where v in :versions", ProductVersion.class)
                .setParameter("versions", permits.stream().map(Permit::getProductVersion).distinct().toList()).getResultList();
        return permits.stream().map(permit -> view(permit, now)).toList();
    }
    private Details details(Permit permit, Instant now) {
        return new Details(view(permit, now), permit.getRequest().getId(), name(permit.getIssuedBy()), name(permit.getRevokedBy()),
                permit.getRevocationReason(), permit.getProductVersion().getTerms(),
                permit.getReplaces() == null ? null : link(permit.getReplaces()), replacedBy(permit));
    }
    private PermitLink replacedBy(Permit permit) {
        return em.createQuery("select p from Permit p where p.replaces = :permit", Permit.class).setParameter("permit", permit)
                .getResultStream().findFirst().map(IssuedPermits::link).orElse(null);
    }
    static PermitLink link(Permit permit) { return new PermitLink(permit.getId(), permit.getNumber()); }
    static PermitView view(Permit permit, Instant now) {
        var person = permit.getPerson();
        var version = permit.getProductVersion();
        var product = new ProductView(permit.getProduct().getId(), version.getId(), version.getName(), version.getDuration(),
                version.getAreas().stream().sorted(Comparator.comparing(FishingArea::getName).thenComparing(FishingArea::getId)).map(IssuedPermits::area).toList());
        return new PermitView(permit.getId(), permit.getNumber(), permit.stateAt(now), permit.getHolderFirstName() + " " + permit.getHolderLastName(),
                new PersonView(person.getId(), person.getFirstName(), person.getLastName(), person.getBirthDate(), person.getIdentityStatus()),
                product, permit.getStartsAt(), permit.getEndsAt(), money(permit.getAmount()), permit.getIssuedAt(), permit.getRevokedAt());
    }
    private static String banText(BanView ban) {
        return "Zabrana na području „" + ban.area().name() + "” važi od " + MOMENT.format(ban.from())
                + (ban.until() == null ? " do daljnjeg" : " do " + MOMENT.format(ban.until())) + ". Razlog: " + ban.reason();
    }
    static AreaView area(FishingArea area) { return new AreaView(area.getId(), area.getName()); }
    private static String name(RoleAssignment assignment) { return assignment == null ? null : assignment.getUser().getDisplayName(); }
    private static String money(BigDecimal amount) { return amount.setScale(2, RoundingMode.UNNECESSARY).toPlainString(); }
    private Instant now() { return clock.instant().truncatedTo(ChronoUnit.MICROS); }
}
