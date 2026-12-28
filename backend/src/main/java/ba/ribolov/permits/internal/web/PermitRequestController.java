package ba.ribolov.permits.internal.web;

import ba.ribolov.access.api.OperationalAccess;
import ba.ribolov.billing.api.PermitCharges;
import ba.ribolov.permits.internal.application.PermitRefunds;
import ba.ribolov.permits.internal.application.PermitRequests;
import ba.ribolov.permits.internal.domain.PermitRequest;
import java.util.UUID;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.core.oidc.user.OidcUser;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/permit-requests")
class PermitRequestController {
    private final PermitRequests requests;
    private final PermitRefunds refunds;
    PermitRequestController(PermitRequests requests, PermitRefunds refunds) { this.requests = requests; this.refunds = refunds; }

    @GetMapping
    ResponseEntity<PermitRequests.Page<PermitRequests.RequestView>> list(@AuthenticationPrincipal OidcUser user,
            @RequestHeader("X-Access-Context") UUID context, @RequestParam(defaultValue = "") String search,
            @RequestParam(required = false) PermitRequest.Status status, @RequestParam(defaultValue = "0") int page) {
        return response(HttpStatus.OK, requests.list(OperationalAccess.Caller.from(user), context, search, status, page));
    }
    /** Computes the period, the price and the terms without entering the request. */
    @PostMapping("/preview")
    ResponseEntity<PermitRequests.Quote> preview(@AuthenticationPrincipal OidcUser user, @RequestHeader("X-Access-Context") UUID context,
            @RequestBody PermitRequests.Submit request) {
        return response(HttpStatus.OK, requests.preview(OperationalAccess.Caller.from(user), context, request));
    }
    @PostMapping
    ResponseEntity<PermitRequests.Details> create(@AuthenticationPrincipal OidcUser user, @RequestHeader("X-Access-Context") UUID context,
            @RequestBody PermitRequests.Submit request) {
        return response(HttpStatus.CREATED, requests.create(OperationalAccess.Caller.from(user), context, request));
    }
    @GetMapping("/unissued")
    ResponseEntity<java.util.List<PermitRequests.Unissued>> unissued(@AuthenticationPrincipal OidcUser user,
            @RequestHeader("X-Access-Context") UUID context) {
        return response(HttpStatus.OK, requests.unissued(OperationalAccess.Caller.from(user), context));
    }
    @GetMapping("/{id}")
    ResponseEntity<PermitRequests.Details> get(@AuthenticationPrincipal OidcUser user, @RequestHeader("X-Access-Context") UUID context,
            @PathVariable UUID id) {
        return response(HttpStatus.OK, requests.get(OperationalAccess.Caller.from(user), context, id));
    }
    @PostMapping("/{id}/approval")
    ResponseEntity<PermitRequests.Details> approve(@AuthenticationPrincipal OidcUser user, @RequestHeader("X-Access-Context") UUID context,
            @PathVariable UUID id, @RequestBody PermitRequests.Confirm request) {
        return response(HttpStatus.OK, requests.approve(OperationalAccess.Caller.from(user), context, id, request));
    }
    @PostMapping("/{id}/rejection")
    ResponseEntity<PermitRequests.Details> reject(@AuthenticationPrincipal OidcUser user, @RequestHeader("X-Access-Context") UUID context,
            @PathVariable UUID id, @RequestBody PermitRequests.Close request) {
        return response(HttpStatus.OK, requests.reject(OperationalAccess.Caller.from(user), context, id, request));
    }
    @PostMapping("/{id}/cancellation")
    ResponseEntity<PermitRequests.Details> cancel(@AuthenticationPrincipal OidcUser user, @RequestHeader("X-Access-Context") UUID context,
            @PathVariable UUID id, @RequestBody PermitRequests.Close request) {
        return response(HttpStatus.OK, requests.cancel(OperationalAccess.Caller.from(user), context, id, request));
    }
    /** 201 for a new payment; 200 when the same operation key and data were already recorded. */
    @PostMapping("/{id}/payments")
    ResponseEntity<PermitRequests.Details> pay(@AuthenticationPrincipal OidcUser user, @RequestHeader("X-Access-Context") UUID context,
            @RequestHeader("Idempotency-Key") UUID operationKey, @PathVariable UUID id, @RequestBody PermitCharges.RecordPayment request) {
        var recorded = requests.pay(OperationalAccess.Caller.from(user), context, id, operationKey, request);
        return response(recorded.repeated() ? HttpStatus.OK : HttpStatus.CREATED, recorded.details());
    }
    /** Issues the permit; repeating it returns the permit already issued for the request. */
    @PostMapping("/{id}/permit")
    ResponseEntity<PermitRequests.Details> issue(@AuthenticationPrincipal OidcUser user, @RequestHeader("X-Access-Context") UUID context,
            @PathVariable UUID id) {
        return response(HttpStatus.OK, requests.issue(OperationalAccess.Caller.from(user), context, id));
    }
    /** The administrator asks for the full payment back; the details show the refund with the payment. */
    @PostMapping("/{id}/refunds")
    ResponseEntity<PermitRequests.Details> askRefund(@AuthenticationPrincipal OidcUser user, @RequestHeader("X-Access-Context") UUID context,
            @PathVariable UUID id, @RequestBody PermitRefunds.Ask request) {
        return response(HttpStatus.OK, refunds.ask(OperationalAccess.Caller.from(user), context, id, request));
    }
    /** Approves the refund and revokes the permit of the request that is still in force. */
    @PostMapping("/{id}/refunds/{refundId}/approval")
    ResponseEntity<PermitRequests.Details> approveRefund(@AuthenticationPrincipal OidcUser user, @RequestHeader("X-Access-Context") UUID context,
            @PathVariable UUID id, @PathVariable UUID refundId, @RequestBody PermitRefunds.Approve request) {
        return response(HttpStatus.OK, refunds.approve(OperationalAccess.Caller.from(user), context, id, refundId, request));
    }
    @PostMapping("/{id}/refunds/{refundId}/rejection")
    ResponseEntity<PermitRequests.Details> rejectRefund(@AuthenticationPrincipal OidcUser user, @RequestHeader("X-Access-Context") UUID context,
            @PathVariable UUID id, @PathVariable UUID refundId, @RequestBody PermitRefunds.Reject request) {
        return response(HttpStatus.OK, refunds.reject(OperationalAccess.Caller.from(user), context, id, refundId, request));
    }
    /** Records the payout of an approved refund; the obligation closes, and a request without a permit with it. */
    @PostMapping("/{id}/refunds/{refundId}/execution")
    ResponseEntity<PermitRequests.Details> executeRefund(@AuthenticationPrincipal OidcUser user, @RequestHeader("X-Access-Context") UUID context,
            @PathVariable UUID id, @PathVariable UUID refundId, @RequestBody PermitRefunds.Payout request) {
        return response(HttpStatus.OK, refunds.execute(OperationalAccess.Caller.from(user), context, id, refundId, request));
    }
    private <T> ResponseEntity<T> response(HttpStatus status, T body) {
        return ResponseEntity.status(status).cacheControl(CacheControl.noStore()).body(body);
    }
}
