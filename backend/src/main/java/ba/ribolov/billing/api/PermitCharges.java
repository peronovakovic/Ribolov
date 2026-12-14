package ba.ribolov.billing.api;

import ba.ribolov.access.model.RoleAssignment;
import ba.ribolov.billing.model.Obligation;
import ba.ribolov.billing.model.Payment;
import ba.ribolov.people.model.Person;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * The obligation of an approved permit request and its payment (UPL-01 to UPL-04). The permit module calls it inside
 * its own transaction, with the staff assignment it has already checked; the payment rules stay with billing.
 */
public interface PermitCharges {
    /** Dates are business dates; amounts are text with a decimal point. */
    record PaymentView(UUID id, Payment.Method method, String amount, LocalDate collectedOn, String reference, String note,
                       String recordedBy, Instant recordedAt, Instant reversedAt, String reversedBy, String reversalReason) {}
    record RecordPayment(Payment.Method method, String amount, LocalDate collectedOn, String reference, String note) {}
    /** The state of the obligation and its payments, oldest first; {@code decisionReason} explains an exemption or closing. */
    record Settlement(Obligation.State state, LocalDate dueDate, String decisionReason, List<PaymentView> payments) {}

    /** Opens the obligation of an approved request; a price of zero is exempted at once on the product's basis. */
    Obligation open(RoleAssignment approver, Person person, BigDecimal amount, String exemptionBasis, LocalDate dueDate);

    /** Locks the obligation for the rest of the transaction, so that a payment or closing waits, and returns its state. */
    Obligation.State lock(Obligation obligation);

    Map<UUID, Obligation.State> states(Collection<Obligation> obligations);

    Settlement settlement(Obligation obligation);

    /**
     * Records the full payment. The operation key is chosen by the client for one submission: true means that it
     * repeated a payment already recorded and nothing was written.
     */
    boolean record(RoleAssignment staff, Obligation obligation, UUID operationKey, RecordPayment payment);

    /** Closes the obligation of a cancelled request, while no payment settles it. */
    void close(RoleAssignment staff, Obligation obligation, String reason);
}
