package ba.ribolov.billing.internal.web;

import jakarta.persistence.EntityNotFoundException;
import jakarta.persistence.OptimisticLockException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.*;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.web.bind.MissingRequestHeaderException;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;

@RestControllerAdvice(assignableTypes = {ObligationController.class, PortalMembershipController.class})
class BillingErrors {
    @ExceptionHandler(AccessDeniedException.class)
    ResponseEntity<ProblemDetail> denied(AccessDeniedException error) { return problem(HttpStatus.FORBIDDEN, error.getMessage()); }
    @ExceptionHandler(EntityNotFoundException.class)
    ResponseEntity<ProblemDetail> missing(EntityNotFoundException error) { return problem(HttpStatus.NOT_FOUND, "Zapis nije dostupan."); }
    @ExceptionHandler({OptimisticLockException.class, org.springframework.orm.ObjectOptimisticLockingFailureException.class})
    ResponseEntity<ProblemDetail> stale(Exception error) { return problem(HttpStatus.CONFLICT, "Podaci su promijenjeni. Osvježite pregled i ponovite izmjenu."); }
    @ExceptionHandler({DataIntegrityViolationException.class, org.hibernate.exception.ConstraintViolationException.class})
    ResponseEntity<ProblemDetail> conflict(Exception error) {
        return problem(HttpStatus.CONFLICT, "Uplata je u međuvremenu evidentirana ili broj potvrde odnosno referenca već postoji. Osvježite pregled.");
    }
    @ExceptionHandler(IllegalStateException.class)
    ResponseEntity<ProblemDetail> state(IllegalStateException error) { return problem(HttpStatus.CONFLICT, error.getMessage()); }
    @ExceptionHandler(IllegalArgumentException.class)
    ResponseEntity<ProblemDetail> invalid(IllegalArgumentException error) { return problem(HttpStatus.BAD_REQUEST, error.getMessage()); }
    @ExceptionHandler(MissingRequestHeaderException.class)
    ResponseEntity<ProblemDetail> header(MissingRequestHeaderException error) {
        return problem(HttpStatus.BAD_REQUEST, "Idempotency-Key".equalsIgnoreCase(error.getHeaderName())
                ? "Nedostaje ključ operacije. Osvježite pregled i ponovite unos." : "Odaberite aktivnu ulogu.");
    }
    @ExceptionHandler({HttpMessageNotReadableException.class, MethodArgumentTypeMismatchException.class})
    ResponseEntity<ProblemDetail> unreadable(Exception error) {
        return problem(HttpStatus.BAD_REQUEST, "Podaci nisu ispravno uneseni. Provjerite datum, način plaćanja i obavezna polja.");
    }
    private ResponseEntity<ProblemDetail> problem(HttpStatus status, String detail) {
        return ResponseEntity.status(status).cacheControl(CacheControl.noStore()).body(ProblemDetail.forStatusAndDetail(status, detail));
    }
}
