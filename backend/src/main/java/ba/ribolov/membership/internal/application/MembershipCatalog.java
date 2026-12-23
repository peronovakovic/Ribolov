package ba.ribolov.membership.internal.application;

import ba.ribolov.access.api.OperationalAccess;
import ba.ribolov.access.api.Role;
import ba.ribolov.access.model.RoleAssignment;
import ba.ribolov.membership.internal.domain.MembershipEvent;
import ba.ribolov.membership.model.MembershipCategory;
import ba.ribolov.membership.model.MembershipFee;
import jakarta.persistence.EntityManager;
import jakarta.persistence.EntityNotFoundException;
import jakarta.persistence.LockModeType;
import jakarta.persistence.OptimisticLockException;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Membership categories of an association and their price list. The administrator of the
 * association maintains them; operators read them when they enter a membership request.
 */
@Service
@Transactional
public class MembershipCatalog {
    static final Set<Role> STAFF = Set.of(Role.ASSOCIATION_ADMIN, Role.OPERATOR);
    private static final Set<Role> ADMINISTRATOR = Set.of(Role.ASSOCIATION_ADMIN);

    /**
     * {@code validUntil} is the day on which the next version takes over, or null for the latest
     * one. {@code used} means that a membership was requested under this price, so the amount is final.
     */
    public record FeeView(UUID id, Long version, LocalDate validFrom, LocalDate validUntil, String amount, boolean used,
                          String createdBy, Instant createdAt) {}
    /** {@code exemptionAllowed} means that the administrator may exempt members of the category from paying the fee. */
    /** {@code regular}: the category every association has, which is never retired. */
    public record CategoryView(UUID id, Long version, String name, Instant retiredAt, boolean exemptionAllowed, boolean regular, List<FeeView> fees) {}
    /** A missing {@code exemptionAllowed} means no. */
    public record CreateCategory(String name, Boolean exemptionAllowed) {
        public CreateCategory(String name) { this(name, null); }
    }
    public record Retire(Long version) {}
    public record SetExemption(Long version, Boolean allowed) {}
    public record SetFee(LocalDate validFrom, String amount) {}
    /** {@code version} is the version of the price. */
    public record CorrectFee(Long version, String amount, String reason) {}

    private final EntityManager em;
    private final OperationalAccess access;
    private final Clock clock;
    public MembershipCatalog(EntityManager em, OperationalAccess access, Clock clock) {
        this.em = em; this.access = access; this.clock = clock;
    }

    @Transactional(readOnly = true)
    public List<CategoryView> list(OperationalAccess.Caller caller, UUID contextId) {
        var context = access.require(caller, contextId, STAFF);
        return views(em.createQuery("select c from MembershipCategory c where c.organization = :organization order by c.regular desc, c.name, c.id",
                MembershipCategory.class).setParameter("organization", context.getOrganization()).setMaxResults(200).getResultList());
    }

    public CategoryView create(OperationalAccess.Caller caller, UUID contextId, CreateCategory request) {
        var context = access.require(caller, contextId, ADMINISTRATOR);
        var category = new MembershipCategory(context, request.name(), Boolean.TRUE.equals(request.exemptionAllowed()));
        // Compared here, not in the database, so that letters with diacritics match regardless of its collation.
        boolean exists = em.createQuery("select c.name from MembershipCategory c where c.organization = :organization and c.retiredAt is null",
                String.class).setParameter("organization", context.getOrganization()).getResultList().stream()
                .anyMatch(name -> name.equalsIgnoreCase(category.getName()));
        if (exists) throw new IllegalStateException("Kategorija s tim nazivom već postoji.");
        em.persist(category);
        em.flush();
        em.persist(MembershipEvent.categoryCreated(context, category, now()));
        em.flush();
        return view(category);
    }

    public CategoryView retire(OperationalAccess.Caller caller, UUID contextId, UUID id, Retire request) {
        var context = access.require(caller, contextId, ADMINISTRATOR);
        var category = requireOwn(context, id);
        version(request.version(), category.getVersion());
        category.retire(now());
        em.flush();
        em.persist(MembershipEvent.categoryRetired(context, category, now()));
        em.flush();
        return view(category);
    }

    /** Whether members of the category may be exempted from paying; an exemption already granted stays. */
    public CategoryView setExemption(OperationalAccess.Caller caller, UUID contextId, UUID id, SetExemption request) {
        var context = access.require(caller, contextId, ADMINISTRATOR);
        var category = requireOwn(context, id);
        version(request.version(), category.getVersion());
        if (request.allowed() == null) throw new IllegalArgumentException("Navedite da li kategorija dopušta oslobađanje od plaćanja.");
        category.allowExemption(request.allowed());
        em.flush();
        em.persist(MembershipEvent.exemptionChanged(context, category, now()));
        em.flush();
        return view(category);
    }

    /** A price change is a new version from a date; versions already in the list stay as they are. */
    public CategoryView setFee(OperationalAccess.Caller caller, UUID contextId, UUID categoryId, SetFee request) {
        var context = access.require(caller, contextId, ADMINISTRATOR);
        var category = requireOwn(context, categoryId);
        var fee = new MembershipFee(category, context, request.validFrom(), request.amount(), now());
        em.persist(fee);
        em.flush();
        em.persist(MembershipEvent.feeSet(context, fee, now()));
        em.flush();
        return view(category);
    }

    /** For a typing mistake only: once a membership was requested under a price, its amount is final. */
    public CategoryView correctFee(OperationalAccess.Caller caller, UUID contextId, UUID categoryId, UUID feeId, CorrectFee request) {
        var context = access.require(caller, contextId, ADMINISTRATOR);
        var category = requireOwn(context, categoryId);
        var fee = feeId == null ? null : em.find(MembershipFee.class, feeId, LockModeType.PESSIMISTIC_WRITE);
        if (fee == null || !fee.getCategory().getId().equals(category.getId())) throw new EntityNotFoundException("Cijena nije dostupna.");
        version(request.version(), fee.getVersion());
        if (request.reason() == null || request.reason().isBlank() || request.reason().strip().length() > 1000)
            throw new IllegalArgumentException("Unesite razlog, najviše 1000 znakova.");
        long requests = em.createQuery("select count(m) from Membership m where m.fee = :fee", Long.class)
                .setParameter("fee", fee).getSingleResult();
        if (requests > 0) throw new IllegalStateException(
                "Po ovoj cijeni već postoji zahtjev za članstvo, pa se iznos ne mijenja. Unesite novu cijenu s kasnijim početkom važenja.");
        BigDecimal previous = fee.correct(request.amount());
        em.flush();
        em.persist(MembershipEvent.feeCorrected(context, fee, previous, request.reason(), now()));
        em.flush();
        return view(category);
    }

    /** A category of another association is reported exactly like a missing one. */
    MembershipCategory requireOwn(RoleAssignment context, UUID id) {
        if (id == null) throw new IllegalArgumentException("Kategorija je obavezna.");
        return em.createQuery("select c from MembershipCategory c where c.id = :id and c.organization = :organization", MembershipCategory.class)
                .setParameter("id", id).setParameter("organization", context.getOrganization())
                .getResultStream().findFirst().orElseThrow(() -> new EntityNotFoundException("Kategorija nije dostupna."));
    }
    static String money(BigDecimal amount) { return amount.setScale(2, RoundingMode.UNNECESSARY).toPlainString(); }

    private CategoryView view(MembershipCategory category) { return views(List.of(category)).get(0); }
    private List<CategoryView> views(List<MembershipCategory> categories) {
        if (categories.isEmpty()) return List.of();
        var fees = em.createQuery("select f from MembershipFee f join fetch f.createdBy a join fetch a.user"
                        + " where f.category in :categories order by f.validFrom, f.id", MembershipFee.class)
                .setParameter("categories", categories).getResultList();
        var used = new HashSet<>(em.createQuery("select distinct m.fee.id from Membership m where m.category in :categories", UUID.class)
                .setParameter("categories", categories).getResultList());
        var result = new ArrayList<CategoryView>();
        for (var category : categories) {
            var own = fees.stream().filter(fee -> fee.getCategory().getId().equals(category.getId())).toList();
            var views = new ArrayList<FeeView>();
            for (int i = 0; i < own.size(); i++) {
                var fee = own.get(i);
                views.add(new FeeView(fee.getId(), fee.getVersion(), fee.getValidFrom(), i + 1 < own.size() ? own.get(i + 1).getValidFrom() : null,
                        money(fee.getAmount()), used.contains(fee.getId()), fee.getCreatedBy().getUser().getDisplayName(), fee.getCreatedAt()));
            }
            result.add(new CategoryView(category.getId(), category.getVersion(), category.getName(), category.getRetiredAt(),
                    category.isExemptionAllowed(), category.isRegular(), views));
        }
        return result;
    }
    private void version(Long expected, Long actual) {
        if (expected == null || !expected.equals(actual)) throw new OptimisticLockException("Podaci su promijenjeni. Osvježite pregled.");
    }
    private Instant now() { return clock.instant().truncatedTo(ChronoUnit.MICROS); }
}