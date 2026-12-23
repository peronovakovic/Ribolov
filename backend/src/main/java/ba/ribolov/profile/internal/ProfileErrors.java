package ba.ribolov.profile.internal;

import jakarta.persistence.OptimisticLockException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

@RestControllerAdvice(assignableTypes = ProfileController.class)
class ProfileErrors {
    @ExceptionHandler(AccessDeniedException.class)
    ResponseEntity<ProblemDetail> denied(AccessDeniedException error) { return problem(HttpStatus.FORBIDDEN, error.getMessage()); }
    @ExceptionHandler({IllegalArgumentException.class, HttpMessageNotReadableException.class})
    ResponseEntity<ProblemDetail> invalid(Exception error) {
        return problem(HttpStatus.BAD_REQUEST, error instanceof IllegalArgumentException ? error.getMessage() : "Slika nije ispravno poslana.");
    }
    @ExceptionHandler({OptimisticLockException.class, org.springframework.orm.ObjectOptimisticLockingFailureException.class,
            DataIntegrityViolationException.class})
    ResponseEntity<ProblemDetail> conflict(Exception error) { return problem(HttpStatus.CONFLICT, "Slika je u međuvremenu promijenjena. Pokušajte ponovo."); }
    private ResponseEntity<ProblemDetail> problem(HttpStatus status, String detail) {
        return ResponseEntity.status(status).cacheControl(CacheControl.noStore()).body(ProblemDetail.forStatusAndDetail(status, detail));
    }
}
