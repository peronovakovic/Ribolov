package ba.ribolov.permits.internal.application;

import ba.ribolov.permits.internal.domain.PermitRequest;
import ba.ribolov.permits.internal.domain.PermitRequest.Status;
import jakarta.persistence.EntityManager;
import jakarta.persistence.LockModeType;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * DOZ-06: an approved request whose payment term passed without a payment expires by itself. The obligation stays open, so
 * that staff can still record money collected in time. Runs for no user; in PostgreSQL the row policies show this job only
 * overdue unpaid requests and let it do nothing but expire them.
 */
@Service
public class PermitRequestExpiry {
    private final EntityManager em;
    private final PermitConditions conditions;
    private final boolean databaseContext;
    PermitRequestExpiry(EntityManager em, PermitConditions conditions, @Value("${ribolov.database.identity-context:true}") boolean databaseContext) {
        this.em = em; this.conditions = conditions; this.databaseContext = databaseContext;
    }

    /** One request in its own transaction; a request that staff work on now is left for the next run. */
    @Transactional
    public boolean expireNext() {
        if (databaseContext) em.createNativeQuery("select set_config('ribolov.permit_expiry_worker', 'true', true)").getSingleResult();
        var now = conditions.now();
        var due = em.createQuery("select r from PermitRequest r where r.status = :approved and r.paymentDueAt <= :now"
                        + " and not exists (select y from Payment y where y.obligation = r.obligation and y.reversedAt is null)"
                        + " and not exists (select o from Obligation o where o = r.obligation and o.outcome is not null)"
                        + " order by r.paymentDueAt, r.id", PermitRequest.class)
                .setParameter("approved", Status.APPROVED).setParameter("now", now).setMaxResults(1)
                .setLockMode(LockModeType.PESSIMISTIC_WRITE).setHint("jakarta.persistence.lock.timeout", -2).getResultList();
        if (due.isEmpty()) return false;
        due.get(0).expire(now);
        em.flush();
        return true;
    }
}
