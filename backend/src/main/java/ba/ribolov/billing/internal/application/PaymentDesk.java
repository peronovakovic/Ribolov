package ba.ribolov.billing.internal.application;

import ba.ribolov.access.model.RoleAssignment;
import ba.ribolov.billing.model.Obligation;
import ba.ribolov.billing.model.Obligation.Kind;
import ba.ribolov.billing.model.Obligation.State;
import ba.ribolov.billing.model.Payment;
import jakarta.persistence.EntityManager;
import jakarta.persistence.LockModeType;
import java.time.Instant;
import java.time.LocalDate;
import java.util.UUID;
import org.springframework.stereotype.Component;

/** Recording the full payment of an obligation, the same for a membership fee and for a permit (UPL-02 to UPL-04). */
@Component
class PaymentDesk {
    record Entry(Payment.Method method, String amount, LocalDate collectedOn, String reference, String note) {}

    private final EntityManager em;
    PaymentDesk(EntityManager em) { this.em = em; }

    /** Locks the obligation, so that payments and decisions on it are decided one after the other. */
    void lock(Obligation obligation) {
        em.refresh(obligation, LockModeType.PESSIMISTIC_WRITE);
    }

    /**
     * Records the full payment of a locked, unsettled obligation. The operation key is chosen by the client for one
     * submission: repeating it with the same data returns true and writes nothing, with other data it is refused.
     */
    boolean record(RoleAssignment staff, Obligation obligation, UUID operationKey, Entry entry, Instant now, LocalDate today) {
        if (operationKey == null) throw new IllegalArgumentException("Nedostaje ključ operacije.");
        if (entry == null) throw new IllegalArgumentException("Unesite podatke o uplati.");
        var repeated = em.createQuery("select x from Payment x where x.organization = :organization and x.operationKey = :key", Payment.class)
                .setParameter("organization", obligation.getOrganization()).setParameter("key", operationKey).getResultStream().findFirst();
        if (repeated.isPresent()) {
            if (!repeated.get().sameAs(obligation, entry.method(), entry.amount(), entry.collectedOn(), entry.reference(), entry.note()))
                throw new IllegalStateException("Ovaj ključ operacije je već upotrijebljen za drugu uplatu. Osvježite pregled i unesite uplatu ponovo.");
            return true;
        }
        boolean permit = obligation.getKind() == Kind.PERMIT;
        var state = obligation.state(paid(obligation));
        if (state != State.UNSETTLED) throw new IllegalStateException(switch (state) {
            case SETTLED -> permit ? "Dozvola je već plaćena. Osvježite pregled." : "Članarina je već plaćena. Osvježite pregled.";
            case EXEMPTED -> permit ? "Dozvola je besplatna i ne plaća se." : "Član je oslobođen plaćanja ove članarine.";
            default -> "Obaveza je zatvorena i uplata se više ne očekuje.";
        });
        var payment = new Payment(obligation, staff, operationKey, entry.method(), entry.amount(), entry.collectedOn(),
                entry.reference(), entry.note(), now, today);
        var sameReference = em.createQuery("select count(x) from Payment x where x.organization = :organization and x.method = :method"
                        + " and upper(x.reference) = upper(:reference) and x.reversedAt is null"
                        + (payment.getMethod() == Payment.Method.CASH ? " and x.collectedOn >= :yearStart and x.collectedOn < :nextYear" : ""), Long.class)
                .setParameter("organization", obligation.getOrganization()).setParameter("method", payment.getMethod())
                .setParameter("reference", payment.getReference());
        if (payment.getMethod() == Payment.Method.CASH) {
            var yearStart = payment.getCollectedOn().withDayOfYear(1);
            sameReference.setParameter("yearStart", yearStart).setParameter("nextYear", yearStart.plusYears(1));
        }
        if (sameReference.getSingleResult() > 0) throw new IllegalStateException(payment.getMethod() == Payment.Method.CASH
                ? "Blagajnička potvrda s tim brojem je već evidentirana u ovoj godini."
                : "Uplata s tom referencom transakcije je već evidentirana.");
        em.persist(payment);
        em.flush();
        return false;
    }

    boolean paid(Obligation obligation) {
        return em.createQuery("select count(x) from Payment x where x.obligation = :obligation and x.reversedAt is null", Long.class)
                .setParameter("obligation", obligation).getSingleResult() > 0;
    }
}
