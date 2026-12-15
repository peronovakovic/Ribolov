package ba.ribolov.permits.internal.application;

import ba.ribolov.access.api.PortalAccounts;
import ba.ribolov.people.model.IdentityStatus;
import ba.ribolov.people.model.Person;
import ba.ribolov.permits.internal.application.IssuedPermits.BanView;
import ba.ribolov.permits.internal.application.IssuedPermits.PermitLink;
import ba.ribolov.permits.internal.application.IssuedPermits.PermitView;
import ba.ribolov.permits.internal.domain.Permit;
import ba.ribolov.permits.internal.domain.ProductVersion;
import ba.ribolov.rules.api.FishingBans;
import jakarta.persistence.EntityManager;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * The angler's own permits in the portal (DOZ-13): every permit issued to the person that the signed-in account
 * represents, with its state now and the QR of its number, its issuer and terms, and the bans in its coverage from now to
 * its end. An angler sees nothing of other people and not who in the association revoked a permit.
 */
@Service
@Transactional(readOnly = true)
public class AnglerPermits {
    /** The latest permits shown; a person holds far fewer in practice. */
    static final int LIMIT = 100;

    /** The person as the association keeps them now; a permit carries the holder's name at issue. */
    public record Holder(String firstName, String lastName, LocalDate birthDate, IdentityStatus identityStatus) {}
    /**
     * One permit of the angler. {@code bans} are those in its coverage from now, or from its start, to its end, for a
     * permit that is valid or has not started; none for an expired or revoked one.
     */
    public record OwnPermit(PermitView permit, String issuer, String terms, String revocationReason, PermitLink replaces,
                            PermitLink replacedBy, List<BanView> bans) {}
    /** {@code holder} is null while the account represents no person, and then there are no permits. */
    public record Overview(Holder holder, List<OwnPermit> permits, Instant checkedAt) {}

    private final EntityManager em;
    private final PortalAccounts accounts;
    private final FishingBans bans;
    private final Clock clock;
    public AnglerPermits(EntityManager em, PortalAccounts accounts, FishingBans bans, Clock clock) {
        this.em = em; this.accounts = accounts; this.bans = bans; this.clock = clock;
    }

    /** The permits of the person the account represents now, the latest issued first. */
    public Overview overview(PortalAccounts.Caller caller, UUID contextId) {
        var angler = accounts.requireAngler(caller, contextId);
        var now = clock.instant().truncatedTo(ChronoUnit.MICROS);
        var person = em.createQuery("select a.person from PersonAccount a where a.user = :user and a.endedAt is null", Person.class)
                .setParameter("user", angler.getUser()).getResultStream().findFirst().orElse(null);
        if (person == null) return new Overview(null, List.of(), now);
        var permits = em.createQuery("select p from Permit p join fetch p.productVersion join fetch p.organization where p.person = :person"
                        + " order by p.issuedAt desc, p.id", Permit.class)
                .setParameter("person", person).setMaxResults(LIMIT).getResultList();
        var holder = new Holder(person.getFirstName(), person.getLastName(), person.getBirthDate(), person.getIdentityStatus());
        if (permits.isEmpty()) return new Overview(holder, List.of(), now);
        // The coverage of all versions and the replacements of all permits, each in one query.
        em.createQuery("select distinct v from ProductVersion v left join fetch v.areas where v in :versions", ProductVersion.class)
                .setParameter("versions", permits.stream().map(Permit::getProductVersion).distinct().toList()).getResultList();
        Map<UUID, Permit> replacements = em.createQuery("select p from Permit p join fetch p.replaces r where r in :permits", Permit.class)
                .setParameter("permits", permits).getResultList().stream()
                .collect(Collectors.toMap(p -> p.getReplaces().getId(), Function.identity()));
        var own = permits.stream().map(permit -> {
            var replacedBy = replacements.get(permit.getId());
            return new OwnPermit(IssuedPermits.view(permit, now), permit.getOrganization().getName(), permit.getProductVersion().getTerms(),
                    permit.getRevocationReason(), permit.getReplaces() == null ? null : IssuedPermits.link(permit.getReplaces()),
                    replacedBy == null ? null : IssuedPermits.link(replacedBy), ahead(permit, now));
        }).toList();
        return new Overview(holder, own, now);
    }

    /** Bans in the coverage of a permit that is valid or has not started, from now or its start until its end. */
    private List<BanView> ahead(Permit permit, Instant now) {
        var state = permit.stateAt(now);
        if (state != Permit.State.VALID && state != Permit.State.UPCOMING) return List.of();
        var from = permit.getStartsAt().isAfter(now) ? permit.getStartsAt() : now;
        return bans.blocking(permit.getProductVersion().getAreas(), from, permit.getEndsAt()).stream()
                .map(ban -> new BanView(new IssuedPermits.AreaView(ban.areaId(), ban.areaName()), ban.from(), ban.until(), ban.reason())).toList();
    }
}
