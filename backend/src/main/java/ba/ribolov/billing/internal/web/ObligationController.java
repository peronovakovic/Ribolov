package ba.ribolov.billing.internal.web;

import ba.ribolov.access.api.OperationalAccess;
import ba.ribolov.billing.internal.application.FeeLedger;
import ba.ribolov.billing.model.Obligation;
import java.util.List;
import java.util.UUID;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.core.oidc.user.OidcUser;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/obligations")
class ObligationController {
    private final FeeLedger ledger;
    ObligationController(FeeLedger ledger) { this.ledger = ledger; }

    @GetMapping
    ResponseEntity<FeeLedger.Page<FeeLedger.View>> list(@AuthenticationPrincipal OidcUser user,
            @RequestHeader("X-Access-Context") UUID context, @RequestParam(defaultValue = "") String search,
            @RequestParam(required = false) Obligation.State state, @RequestParam(required = false) List<UUID> membership,
            @RequestParam(defaultValue = "0") int page) {
        return response(ledger.listOf(OperationalAccess.Caller.from(user), context, search, state, membership == null ? List.<UUID>of() : membership, page));
    }
    @GetMapping("/{id}")
    ResponseEntity<FeeLedger.Details> get(@AuthenticationPrincipal OidcUser user,
            @RequestHeader("X-Access-Context") UUID context, @PathVariable UUID id) {
        return response(ledger.get(OperationalAccess.Caller.from(user), context, id));
    }
    /** 201 for a new payment; 200 when the same operation key and data were already recorded. */
    @PostMapping("/{id}/payments")
    ResponseEntity<FeeLedger.Details> record(@AuthenticationPrincipal OidcUser user,
            @RequestHeader("X-Access-Context") UUID context, @RequestHeader("Idempotency-Key") UUID operationKey,
            @PathVariable UUID id, @RequestBody FeeLedger.RecordPayment request) {
        var recorded = ledger.record(OperationalAccess.Caller.from(user), context, id, operationKey, request);
        return ResponseEntity.status(recorded.repeated() ? 200 : 201).cacheControl(CacheControl.noStore()).body(recorded.details());
    }
    @PostMapping("/{id}/payments/{paymentId}/reversal")
    ResponseEntity<FeeLedger.Details> reverse(@AuthenticationPrincipal OidcUser user,
            @RequestHeader("X-Access-Context") UUID context, @PathVariable UUID id, @PathVariable UUID paymentId,
            @RequestBody FeeLedger.Reverse request) {
        return response(ledger.reverse(OperationalAccess.Caller.from(user), context, id, paymentId, request));
    }
    @PostMapping("/{id}/exemption")
    ResponseEntity<FeeLedger.Details> exempt(@AuthenticationPrincipal OidcUser user,
            @RequestHeader("X-Access-Context") UUID context, @PathVariable UUID id, @RequestBody FeeLedger.Decide request) {
        return response(ledger.exempt(OperationalAccess.Caller.from(user), context, id, request));
    }
    @PostMapping("/{id}/closure")
    ResponseEntity<FeeLedger.Details> close(@AuthenticationPrincipal OidcUser user,
            @RequestHeader("X-Access-Context") UUID context, @PathVariable UUID id, @RequestBody FeeLedger.Decide request) {
        return response(ledger.close(OperationalAccess.Caller.from(user), context, id, request));
    }
    private <T> ResponseEntity<T> response(T body) { return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(body); }
}
