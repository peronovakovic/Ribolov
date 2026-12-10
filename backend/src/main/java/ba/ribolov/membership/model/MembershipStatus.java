package ba.ribolov.membership.model;

/** Expiry and a future start follow from the dates of the period; they are not statuses. */
public enum MembershipStatus { REQUESTED, APPROVED, SUSPENDED, REJECTED, CANCELLED, TERMINATED }