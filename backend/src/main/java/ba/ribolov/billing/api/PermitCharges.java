package ba.ribolov.billing.api;

import ba.ribolov.access.model.RoleAssignment;
import ba.ribolov.billing.model.Obligation;
import ba.ribolov.billing.model.Payment;
import ba.ribolov.billing.model.Refund;
import ba.ribolov.people.model.Person;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * The obligation of an approved permit request, its payment and the refund of that payment (UPL-01 to UPL-04, UPL-07).
 * The permit module calls it inside its own transaction, with the staff assignment it has already checked; the payment
 * and refund rules stay with billing.
 */
public interface PermitCharges {
    /** Dates are business dates; amounts are text with a decimal point. */
    record PaymentView(UUID id, Payment.Method method, String amount, LocalDate collectedOn, String reference, String note,
                       String recordedBy, Instant recordedAt, Instant reversedAt, String reversedBy, String reversalReason) {}
    record RecordPayment(Payment.Method method, String amount, LocalDate collectedOn, String reference, String note) {}
    /**
     * A refund of the payment {@code paymentId} with its steps: the request, the decision, and the payout with its business
     * date and reference. Fields of a step that was not taken are null.
     */
    record RefundView(UUID id, Long version, UUID paymentId, String amount, Refund.Status status, String reason, String requestedBy,
                      Instant requestedAt, String decidedBy, Instant decidedAt, String rejectionReason, Payment.Method method, LocalDate paidOn,
                      String reference, String executedBy, Instant executedAt) {}
    /** How and on which day the money was returned, with the reference of the outgoing transfer or the cash voucher. */
    record RecordPayout(Payment.Method method, LocalDate paidOn, String reference) {}
    /**
     * The state of the obligation, its payments and the refunds of those payments, oldest first; {@code decisionReason}
     * explains an exemption or closing.
     */
    record Settlement(Obligation.State state, LocalDate dueDate, String decisionReason, List<PaymentView> payments, List<RefundView> refunds) {}

    /** Opens the obligation of an approved request; a price of zero is exempted at once on the product's basis. */
    Obligation open(RoleAssignment approver, Person person, BigDecimal amount, String exemptionBasis, LocalDate dueDate);

    /** Locks the obligation for the rest of the transaction, so that a payment, refund or closing waits, and returns its state. */
    Obligation.State lock(Obligation obligation);

    Map<UUID, Obligation.State> states(Collection<Obligation> obligations);

    /** The status of the latest refund of every obligation that has one. */
    Map<UUID, Refund.Status> refunds(Collection<Obligation> obligations);

    Settlement settlement(Obligation obligation);

    /**
     * Records the full payment. The operation key is chosen by the client for one submission: true means that it
     * repeated a payment already recorded and nothing was written.
     */
    boolean record(RoleAssignment staff, Obligation obligation, UUID operationKey, RecordPayment payment);

    /** Closes the obligation of a cancelled request, while no payment settles it. */
    void close(RoleAssignment staff, Obligation obligation, String reason);

    /** Whether a requested, approved or executed refund holds the payment of the obligation, which then pays for no permit. */
    boolean refunding(Obligation obligation);

    /** A refund of the obligation's payment; any other is reported like a missing one. */
    RefundView refund(Obligation obligation, UUID refundId);

    /** UPL-07: the administrator asks for the full payment of a settled obligation back. */
    RefundView requestRefund(RoleAssignment administrator, Obligation obligation, String reason);

    /** The caller has revoked every permit that the payment keeps in force (ODL-14); {@code version} is the refund's. */
    void approveRefund(RoleAssignment administrator, Obligation obligation, UUID refundId, Long version);

    void rejectRefund(RoleAssignment administrator, Obligation obligation, UUID refundId, Long version, String reason);

    /** Records the payout of an approved refund and closes the obligation, which is then no longer owed. */
    void executeRefund(RoleAssignment administrator, Obligation obligation, UUID refundId, Long version, RecordPayout payout);
}
