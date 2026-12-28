package ba.ribolov.permits.internal.web;

import jakarta.persistence.EntityNotFoundException;
import jakarta.persistence.OptimisticLockException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.*;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.web.bind.MissingRequestHeaderException;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;

@RestControllerAdvice(assignableTypes = {PermitProductController.class, PermitRequestController.class, PermitController.class,
        PortalPermitController.class, PortalPermitRequestController.class})
class PermitErrors {
    @ExceptionHandler(AccessDeniedException.class)
    ResponseEntity<ProblemDetail> denied(AccessDeniedException error) { return problem(HttpStatus.FORBIDDEN, error.getMessage()); }
    @ExceptionHandler(EntityNotFoundException.class)
    ResponseEntity<ProblemDetail> missing(EntityNotFoundException error) {
        // Names what is missing, such as an area that the association does not manage, without describing it.
        return problem(HttpStatus.NOT_FOUND, error.getMessage() == null ? "Zapis nije dostupan." : error.getMessage());
    }
    @ExceptionHandler({OptimisticLockException.class, org.springframework.orm.ObjectOptimisticLockingFailureException.class})
    ResponseEntity<ProblemDetail> stale(Exception error) { return problem(HttpStatus.CONFLICT, "Podaci su promijenjeni. Osvježite pregled i ponovite izmjenu."); }
    @ExceptionHandler({DataIntegrityViolationException.class, org.hibernate.exception.ConstraintViolationException.class})
    ResponseEntity<ProblemDetail> conflict(Exception error, org.springframework.web.method.HandlerMethod handler) {
        Class<?> controller = handler == null ? null : handler.getBeanType();
        return problem(HttpStatus.CONFLICT, controller == PermitRequestController.class || controller == PortalPermitRequestController.class
                ? "Zahtjev ili dozvola su u međuvremenu promijenjeni, ili uslovi za dozvolu više nisu ispunjeni. Osvježite pregled."
                : controller == PermitController.class ? "Dozvola je u međuvremenu promijenjena. Osvježite pregled."
                : "Katalog je u međuvremenu promijenjen ili ponuda nije u skladu s nadležnošću udruženja. Osvježite pregled.");
    }
    @ExceptionHandler(IllegalStateException.class)
    ResponseEntity<ProblemDetail> state(IllegalStateException error) { return problem(HttpStatus.CONFLICT, error.getMessage()); }
    @ExceptionHandler(IllegalArgumentException.class)
    ResponseEntity<ProblemDetail> invalid(IllegalArgumentException error) { return problem(HttpStatus.BAD_REQUEST, error.getMessage()); }
    @ExceptionHandler(MissingRequestHeaderException.class)
    ResponseEntity<ProblemDetail> header(MissingRequestHeaderException error) {
        return problem(HttpStatus.BAD_REQUEST, "Idempotency-Key".equalsIgnoreCase(error.getHeaderName())
                ? "Nedostaje ključ operacije. Osvježite stranicu i ponovite unos." : "Odaberite aktivnu ulogu.");
    }
    @ExceptionHandler({HttpMessageNotReadableException.class, MethodArgumentTypeMismatchException.class,
            org.springframework.web.bind.MissingServletRequestParameterException.class})
    ResponseEntity<ProblemDetail> unreadable(Exception error) {
        return problem(HttpStatus.BAD_REQUEST, "Podaci nisu ispravno uneseni. Provjerite datume, namjenu, trajanje i obavezna polja.");
    }
    private ResponseEntity<ProblemDetail> problem(HttpStatus status, String detail) {
        return ResponseEntity.status(status).cacheControl(CacheControl.noStore()).body(ProblemDetail.forStatusAndDetail(status, detail));
    }
}
