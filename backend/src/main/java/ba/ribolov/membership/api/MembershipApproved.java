package ba.ribolov.membership.api;

import java.time.Instant;
import java.util.UUID;

/**
 * A membership request was approved. It is published inside the approving transaction, so a module
 * that keeps records for the approval writes them together with it or the approval fails as a whole.
 * Restoring a suspended membership is not an approval of a request and publishes nothing.
 */
public record MembershipApproved(UUID membershipId, Instant approvedAt) {}
