package ba.ribolov.people.internal.application;

import ba.ribolov.access.api.OneTimeLinks;
import ba.ribolov.notifications.api.EmailDelivery;
import ba.ribolov.people.internal.domain.AccountInvitation;
import jakarta.persistence.EntityManager;
import jakarta.persistence.LockModeType;
import java.time.Clock;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Sends account invitations in the background. The invitation row is the durable queue: the link
 * is rebuilt from the server key, never stored, and a failed attempt is retried with a growing delay.
 */
@Service
public class AccountInvitationDelivery {
    private final EntityManager em;
    private final OneTimeLinks links;
    private final EmailDelivery mail;
    private final Clock clock;
    private final boolean databaseContext;
    private final String webUrl;
    public AccountInvitationDelivery(EntityManager em, OneTimeLinks links, EmailDelivery mail, Clock clock,
            @Value("${ribolov.database.identity-context:true}") boolean databaseContext, @Value("${ribolov.web-url}") String webUrl) {
        this.em = em; this.links = links; this.mail = mail; this.clock = clock; this.databaseContext = databaseContext; this.webUrl = webUrl;
    }

    /** A row lock prevents simultaneous deliveries. A crash after the mail server accepted the message may send the same link again. */
    @Transactional
    public boolean deliverNext() {
        if (databaseContext) em.createNativeQuery("select set_config('ribolov.account_invitation_worker', 'true', true)").getSingleResult();
        var now = clock.instant();
        var rows = em.createQuery("select i from AccountInvitation i where i.acceptedAt is null and i.revokedAt is null"
                        + " and i.sentAt is null and i.expiresAt > :now and i.nextAttemptAt <= :now and i.attempts < 5 order by i.createdAt, i.id",
                        AccountInvitation.class).setParameter("now", now).setMaxResults(1).setLockMode(LockModeType.PESSIMISTIC_WRITE)
                .setHint("jakarta.persistence.lock.timeout", -2).getResultList();
        if (rows.isEmpty()) return false;
        var invitation = rows.getFirst();
        if (databaseContext) em.createNativeQuery("select set_config('ribolov.delivery_account_invitation_id', :id, true)")
                .setParameter("id", invitation.getId().toString()).getSingleResult();
        try {
            if (!invitation.authorizesAt(now)) throw new IllegalStateException("Invitation authority withdrawn");
            String token = links.token(AccountLinking.LINK_PURPOSE, invitation.getId());
            if (!links.digest(token).equals(invitation.getTokenHash())) throw new IllegalStateException("Invitation key changed");
            // The message names the association only; personal data is shown after sign-in.
            mail.send(invitation.getEmail(), "Povezivanje naloga s evidencijom ribolovca",
                    invitation.getOrganization().getName() + " vas poziva da svoj korisnički nalog u portalu Ribolov povežete sa svojom evidencijom ribolovca.\n\n"
                    + "Otvorite vezu, prijavite se ili napravite nalog s ovom adresom e-pošte i potvrdite adresu. Na kraju ćemo na ovu adresu poslati jednokratni kod za potvrdu povezivanja.\n"
                    + "Prije potvrde prikazat ćemo s čijom evidencijom se nalog povezuje. Poziv važi do " + invitation.getExpiresAt() + " (UTC).\n\n"
                    + webUrl + "#account=" + token + "\n\nAko niste očekivali ovaj poziv, zanemarite poruku.");
            invitation.delivered(now);
        } catch (RuntimeException failure) {
            // The reason is not logged: it could contain the address or the link.
            invitation.failed(now);
        }
        em.flush();
        return true;
    }
}
