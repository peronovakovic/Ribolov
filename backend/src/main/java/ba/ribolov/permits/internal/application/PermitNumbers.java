package ba.ribolov.permits.internal.application;

import ba.ribolov.permits.internal.domain.PermitNumbering;
import ba.ribolov.permits.internal.domain.PermitRequest;
import jakarta.persistence.EntityManager;
import jakarta.persistence.LockModeType;
import java.time.Instant;
import java.time.LocalDate;
import org.springframework.stereotype.Component;

/**
 * Gives out the next number of the year of issue, for a first permit and for a replacement alike (DOZ-08). The counter
 * of the year stays locked until the transaction ends, so two permits never share a number.
 */
@Component
class PermitNumbers {
    private final EntityManager em;
    PermitNumbers(EntityManager em) { this.em = em; }

    String next(Instant now) {
        int year = LocalDate.ofInstant(now, PermitRequest.BUSINESS_ZONE).getYear();
        var numbering = em.find(PermitNumbering.class, year, LockModeType.PESSIMISTIC_WRITE);
        if (numbering == null) {
            // Written at zero before the first number is taken, as the counter only ever grows by one.
            numbering = new PermitNumbering(year);
            em.persist(numbering);
            em.flush();
        }
        return numbering.next();
    }
}
