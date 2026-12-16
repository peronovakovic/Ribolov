package ba.ribolov.permits.api;

import ba.ribolov.organizations.model.Organization;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

/**
 * The permit price list of an association as the public sees it on its web site: every product in sale with the
 * published version offered on the day, or the next one when none is offered yet. Runs in the caller's transaction,
 * after the caller has bound it to the reader of the site; row policies then show only what is public.
 */
public interface PermitOffers {
    record Area(UUID id, String name) {}
    /**
     * {@code duration} is DAY, DATE_RANGE or CALENDAR_YEAR, {@code maxDays} the longest period of a DATE_RANGE permit;
     * {@code price} is in BAM with two decimals, zero for a free permit with its {@code exemptionBasis}.
     */
    record Offer(UUID productId, String name, String duration, Integer maxDays, String price, String exemptionBasis,
                 boolean membershipRequired, LocalDate validFrom, LocalDate validUntil, String terms, List<Area> areas) {}

    List<Offer> offered(Organization issuer, LocalDate day);
}
