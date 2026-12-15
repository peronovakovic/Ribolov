package ba.ribolov.permits.api;

import ba.ribolov.organizations.model.Organization;
import ba.ribolov.permits.model.Permit;
import ba.ribolov.waters.model.FishingArea;
import java.time.Instant;
import java.util.Optional;

/**
 * The check of an issued permit for a place and a moment (PRO-01), for modules that record its outcome. Runs in the
 * caller's transaction, after the caller has checked the acting role and that it may work in the area.
 */
public interface PermitChecks {
    /**
     * PRO-01: the outcome of a check for the chosen area and moment. A permit that is revoked, not yet valid or expired at
     * the moment is not valid anywhere; otherwise the coverage and the bans in the chosen area decide.
     * VALID_AREA_NOT_CHOSEN means that the permit is valid at the moment, but no area was chosen.
     */
    enum Verdict { VALID, VALID_AREA_NOT_CHOSEN, NOT_COVERED, FISHING_BANNED, NOT_YET_VALID, EXPIRED, REVOKED }

    /** A permit with the outcome of its check. */
    record Checked(Permit permit, Verdict verdict) {}

    /**
     * Checks the permit of the association with this number in the area at the moment. A revocation or a ban that came
     * later does not change the outcome of an earlier moment.
     *
     * @return empty when the association issued no permit with this number by that moment
     * @throws IllegalArgumentException when the text is not a permit number
     */
    Optional<Checked> checkAt(Organization issuer, String number, FishingArea area, Instant moment);
}
