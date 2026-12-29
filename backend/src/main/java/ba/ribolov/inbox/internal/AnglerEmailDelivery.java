package ba.ribolov.inbox.internal;

import ba.ribolov.notifications.api.EmailDelivery;
import jakarta.persistence.EntityManager;
import jakarta.persistence.LockModeType;
import java.net.URI;
import java.time.Clock;
import java.time.Instant;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class AnglerEmailDelivery {
    private final EntityManager em;
    private final EmailDelivery mail;
    private final Clock clock;
    private final boolean databaseContext;
    private final String signIn;

    AnglerEmailDelivery(EntityManager em, EmailDelivery mail, Clock clock,
            @Value("${ribolov.database.identity-context:true}") boolean databaseContext,
            @Value("${ribolov.web-url}") String webUrl) {
        this.em = em;
        this.mail = mail;
        this.clock = clock;
        this.databaseContext = databaseContext;
        var uri = URI.create(webUrl);
        if (uri.getHost() == null || uri.getUserInfo() != null || uri.getFragment() != null || uri.getQuery() != null
                || !("https".equalsIgnoreCase(uri.getScheme()) || "http".equalsIgnoreCase(uri.getScheme())))
            throw new IllegalArgumentException("WEB_URL must be a web origin without credentials, query or fragment.");
        signIn = uri.resolve("/oauth2/authorization/keycloak").toASCIIString();
    }

    /** One transaction per message. Concurrent workers skip locked rows. SMTP itself is at-least-once. */
    @Transactional
    public boolean deliverNext() {
        if (databaseContext)
            em.createNativeQuery("select set_config('ribolov.angler_mail_worker', 'true', true)").getSingleResult();
        // Use the same time source as the row policy, even if the application clock is slightly ahead.
        var now = databaseContext ? (Instant) em.createNativeQuery("select clock_timestamp()", Instant.class).getSingleResult()
                : clock.instant();
        var rows = em.createQuery("""
                select e from AnglerEmail e where e.sentAt is null and e.skippedAt is null
                  and e.nextAttemptAt <= :now and e.attempts < :limit order by e.nextAttemptAt, e.id
                """, AnglerEmail.class).setParameter("now", now).setParameter("limit", AnglerEmail.MAX_ATTEMPTS)
                .setMaxResults(1).setLockMode(LockModeType.PESSIMISTIC_WRITE)
                .setHint("jakarta.persistence.lock.timeout", -2).getResultList();
        if (rows.isEmpty()) return false;
        var message = rows.getFirst();
        if (databaseContext)
            em.createNativeQuery("select set_config('ribolov.angler_mail_id', :id, true)")
                    .setParameter("id", message.id.toString()).getSingleResult();
        // RLS exposes the selected contact only while both the account and this event are still eligible.
        var recipients = em.createQuery("select c.email from AnglerContact c where c = :contact and c.email is not null", String.class)
                .setParameter("contact", message.contact).getResultList();
        if (recipients.isEmpty()) {
            message.skip(now);
            return true;
        }
        record Notice(String subject, String detail) {}
        var notice = switch (message.kind) {
            case MEMBERSHIP_APPROVED -> new Notice("Članstvo je odobreno",
                    "U odjeljku „Moja članstva” provjerite status članarine.");
            case MEMBERSHIP_PAID -> new Notice("Evidentirana je uplata članarine",
                    "Status članstva i člansku karticu možete pogledati u odjeljku „Moja članstva”.");
            case PERMIT_PAID -> new Notice("Evidentirana je uplata za dozvolu",
                    "Izdavanje dozvole pratite u odjeljku „Moji zahtjevi”.");
            case PERMIT_ISSUED -> new Notice("Dozvola je izdata",
                    "Dozvolu možete pogledati i preuzeti u odjeljku „Moje dozvole”.");
            case PERMIT_REVOKED -> new Notice("Dozvola je opozvana",
                    "Opozvanu dozvolu više ne možete koristiti. Detalje provjerite u odjeljku „Moje dozvole”.");
            default -> throw new IllegalStateException("Unsupported mail event");
        };
        try {
            mail.send(recipients.getFirst(), "Ribolov – " + notice.subject(), notice.subject() + ".\n\n" + notice.detail()
                    + "\n\nPrijavite se na portal Ribolov i otvorite obavještenja.\n" + signIn
                    + "\n\nZa trenutno stanje provjerite podatke u portalu.");
            message.sent(now);
        } catch (RuntimeException failure) {
            // The exception may contain a private address or the text. Support gets only a queue reference.
            if (message.failed(now))
                LoggerFactory.getLogger(getClass()).warn("Angler mail {} exhausted delivery attempts", message.id);
        }
        return true;
    }
}
