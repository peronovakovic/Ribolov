package ba.ribolov.permits.internal.application;

import ba.ribolov.access.api.OperationalAccess;
import ba.ribolov.access.api.Role;
import ba.ribolov.access.model.RoleAssignment;
import ba.ribolov.billing.api.PermitCharges;
import ba.ribolov.billing.model.Payment;
import ba.ribolov.billing.model.Refund;
import ba.ribolov.permits.internal.domain.Permit;
import ba.ribolov.permits.internal.domain.PermitRequest;
import ba.ribolov.permits.internal.domain.PermitRequest.Status;
import jakarta.persistence.EntityManager;
import jakarta.persistence.EntityNotFoundException;
import jakarta.persistence.LockModeType;
import jakarta.persistence.OptimisticLockException;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * The full refund of the payment of a permit request (UPL-07, ODL-14, KP-18, KP-44). The administrator of the issuer
 * records that the money is asked back, approves or rejects that, and records the payout; the system moves no money.
 * Approval revokes the permit of the request that is still in force, in the same transaction. The executed refund closes
 * the obligation, and a request whose permit was never issued is then closed without issue (DOZ-05).
 */
@Service
@Transactional
public class PermitRefunds {
    private static final Set<Role> STAFF = Set.of(Role.ASSOCIATION_ADMIN, Role.OPERATOR);
    private static final DateTimeFormatter MOMENT = DateTimeFormatter.ofPattern("dd.MM.yyyy. 'u' HH:mm").withZone(PermitRequest.BUSINESS_ZONE);

    /** {@code version} is the version of the request as last seen. */
    public record Ask(Long version, String reason) {}
    /** {@code version} is the version of the refund as last seen. */
    public record Approve(Long version) {}
    public record Reject(Long version, String reason) {}
    /** How and on which business day the money was returned, with the reference of the transfer or the cash voucher. */
    public record Payout(Long version, Payment.Method method, LocalDate paidOn, String reference) {}

    private final EntityManager em;
    private final OperationalAccess access;
    private final PermitCharges charges;
    private final PermitRequests requests;
    private final Clock clock;
    public PermitRefunds(EntityManager em, OperationalAccess access, PermitCharges charges, PermitRequests requests, Clock clock) {
        this.em = em; this.access = access; this.charges = charges; this.requests = requests; this.clock = clock;
    }

    /**
     * UPL-07: asks for the full payment of an approved or issued request back. A permit that has ended is not revoked, so
     * its payment is not refunded (ODL-14).
     */
    public PermitRequests.Details ask(OperationalAccess.Caller caller, UUID contextId, UUID requestId, Ask ask) {
        var context = administrator(caller, contextId);
        if (ask == null) throw new IllegalArgumentException("Unesite razlog povrata.");
        var request = requests.own(context, requestId, true);
        requests.version(ask.version(), request.getVersion());
        if (request.getStatus() != Status.APPROVED && request.getStatus() != Status.ISSUED)
            throw new IllegalStateException("Povrat se evidentira za odobren i plaćen zahtjev.");
        var active = active(request, false);
        if (active.isPresent() && !now().isBefore(active.get().getEndsAt())) throw ended(active.get());
        charges.requestRefund(context, request.getObligation(), ask.reason());
        return requests.details(request);
    }

    /**
     * ODL-14: approval revokes the permit of the request that is still in force, with the reason of the refund, so that
     * no document stays valid without the money that paid for it.
     */
    public PermitRequests.Details approve(OperationalAccess.Caller caller, UUID contextId, UUID requestId, UUID refundId, Approve approve) {
        var context = administrator(caller, contextId);
        if (approve == null) throw new IllegalArgumentException("Potvrdite odobravanje povrata.");
        var request = requests.own(context, requestId, true);
        var refund = requested(request, refundId, approve.version(), "Odobrava se samo zatražen povrat. Osvježite pregled.");
        var now = now();
        var active = active(request, true);
        if (active.isPresent()) {
            if (!now.isBefore(active.get().getEndsAt())) throw ended(active.get());
            active.get().revoke(context, refund.reason(), now);
            // Written before the approval, which the database accepts only once no permit of the request is in force.
            em.flush();
        }
        charges.approveRefund(context, request.getObligation(), refundId, approve.version());
        return requests.details(request);
    }

    public PermitRequests.Details reject(OperationalAccess.Caller caller, UUID contextId, UUID requestId, UUID refundId, Reject reject) {
        var context = administrator(caller, contextId);
        if (reject == null) throw new IllegalArgumentException("Unesite razlog odbijanja.");
        var request = requests.own(context, requestId, true);
        requested(request, refundId, reject.version(), "Odbija se samo zatražen povrat. Osvježite pregled.");
        charges.rejectRefund(context, request.getObligation(), refundId, reject.version(), reject.reason());
        return requests.details(request);
    }

    /**
     * Records the payout of an approved refund. The obligation closes, and a request without a permit is closed without
     * issue, with the reason of the refund.
     */
    public PermitRequests.Details execute(OperationalAccess.Caller caller, UUID contextId, UUID requestId, UUID refundId, Payout payout) {
        var context = administrator(caller, contextId);
        if (payout == null) throw new IllegalArgumentException("Unesite podatke o isplati.");
        var request = requests.own(context, requestId, true);
        var obligation = obligation(request);
        var refund = charges.refund(obligation, refundId);
        charges.executeRefund(context, obligation, refundId, payout.version(),
                new PermitCharges.RecordPayout(payout.method(), payout.paidOn(), payout.reference()));
        if (request.getStatus() == Status.APPROVED) {
            request.closeWithoutIssue(context, refund.reason(), now());
            em.flush();
        }
        return requests.details(request);
    }

    /** Locks the obligation and returns the refund, which must be requested and as last seen. */
    private PermitCharges.RefundView requested(PermitRequest request, UUID refundId, Long version, String notRequested) {
        var obligation = obligation(request);
        charges.lock(obligation);
        var refund = charges.refund(obligation, refundId);
        if (version == null || !version.equals(refund.version())) throw new OptimisticLockException("Podaci su promijenjeni. Osvježite pregled.");
        if (refund.status() != Refund.Status.REQUESTED) throw new IllegalStateException(notRequested);
        return refund;
    }
    private static ba.ribolov.billing.model.Obligation obligation(PermitRequest request) {
        if (request.getObligation() == null) throw new EntityNotFoundException("Povrat nije dostupan.");
        return request.getObligation();
    }
    /** The permit of the request that is not revoked; there is at most one (PODACI-02). */
    private Optional<Permit> active(PermitRequest request, boolean lock) {
        var query = em.createQuery("select p from Permit p where p.request = :request and p.revokedAt is null", Permit.class)
                .setParameter("request", request);
        if (lock) query.setLockMode(LockModeType.PESSIMISTIC_WRITE);
        return query.getResultStream().findFirst();
    }
    private static IllegalStateException ended(Permit permit) {
        return new IllegalStateException("Dozvola " + permit.getNumber() + " je istekla " + MOMENT.format(permit.getEndsAt())
                + ". Povrat se evidentira uz opoziv dozvole, a istekla dozvola se više ne opoziva.");
    }
    private RoleAssignment administrator(OperationalAccess.Caller caller, UUID contextId) {
        var context = access.require(caller, contextId, STAFF);
        if (context.getRole() != Role.ASSOCIATION_ADMIN) throw new AccessDeniedException("Povrat vodi administrator udruženja.");
        return context;
    }
    private Instant now() { return clock.instant().truncatedTo(ChronoUnit.MICROS); }
}
