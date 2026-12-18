package ba.ribolov.permits.internal.application;

import ba.ribolov.organizations.model.Organization;
import ba.ribolov.permits.api.PermitOffers;
import ba.ribolov.permits.internal.domain.ProductVersion;
import jakarta.persistence.EntityManager;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Component
@Transactional(propagation = Propagation.MANDATORY)
class PermitOfferList implements PermitOffers {
    private final EntityManager em;
    PermitOfferList(EntityManager em) { this.em = em; }

    public List<Offer> offered(Organization issuer, LocalDate day) {
        Objects.requireNonNull(issuer, "issuer");
        Objects.requireNonNull(day, "day");
        var versions = em.createQuery("select distinct v from ProductVersion v join fetch v.product p left join fetch v.areas"
                        + " where p.organization = :issuer and p.retiredAt is null and v.publishedAt is not null", ProductVersion.class)
                .setParameter("issuer", issuer).getResultList();
        var byProduct = new LinkedHashMap<UUID, List<ProductVersion>>();
        for (var version : versions) byProduct.computeIfAbsent(version.getProduct().getId(), id -> new ArrayList<>()).add(version);
        return byProduct.values().stream().map(list -> shown(list, day)).flatMap(Optional::stream)
                .sorted(Comparator.comparing(ProductVersion::getName, String.CASE_INSENSITIVE_ORDER).thenComparing(ProductVersion::getValidFrom))
                .map(PermitOfferList::offer).toList();
    }

    /**
     * The version offered on the day, by the rule of a permit request: the latest one that starts by then, unless its own
     * offer has ended. Without one, the next version that starts later, so that an announced offer is shown too.
     */
    private static Optional<ProductVersion> shown(List<ProductVersion> versions, LocalDate day) {
        var started = versions.stream().filter(v -> !v.getValidFrom().isAfter(day)).max(Comparator.comparing(ProductVersion::getValidFrom));
        if (started.isPresent() && (started.get().getValidUntil() == null || day.isBefore(started.get().getValidUntil()))) return started;
        return versions.stream().filter(v -> v.getValidFrom().isAfter(day)).min(Comparator.comparing(ProductVersion::getValidFrom));
    }

    private static Offer offer(ProductVersion version) {
        var areas = version.getAreas().stream().map(area -> new Area(area.getId(), area.getName()))
                .sorted(Comparator.comparing(Area::name, String.CASE_INSENSITIVE_ORDER)).toList();
        return new Offer(version.getProduct().getId(), version.getName(), version.getDuration().name(), version.getMaxDays(),
                version.getPrice().setScale(2, RoundingMode.UNNECESSARY).toPlainString(), version.getExemptionBasis(),
                version.isMembershipRequired(), version.getValidFrom(), version.getValidUntil(), version.getTerms(), areas);
    }
}
