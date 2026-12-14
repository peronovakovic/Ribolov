package ba.ribolov.permits.internal.web;

import ba.ribolov.access.api.OperationalAccess;
import ba.ribolov.billing.api.PermitCharges;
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
    PermitRequestController(PermitRequests requests) { this.requests = requests; }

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
    private <T> ResponseEntity<T> response(HttpStatus status, T body) {
        return ResponseEntity.status(status).cacheControl(CacheControl.noStore()).body(body);
    }
}
