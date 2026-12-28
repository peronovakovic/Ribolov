package ba.ribolov.inbox.internal;

import ba.ribolov.access.api.PortalAccounts;
import ba.ribolov.people.model.Person;
import jakarta.persistence.EntityManager;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.event.EventListener;
import org.springframework.security.authentication.event.InteractiveAuthenticationSuccessEvent;
import org.springframework.security.oauth2.core.oidc.user.OidcUser;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/** Refresh from the signed ID token at login, never from profile edits or addresses supplied by staff. */
@Component
@ConditionalOnProperty(name = "ribolov.database.identity-context", havingValue = "true", matchIfMissing = true)
class AnglerContactSync {
    private final EntityManager em;

    AnglerContactSync(EntityManager em) { this.em = em; }

    @EventListener
    @Transactional
    public void onLogin(InteractiveAuthenticationSuccessEvent event) {
        if (!(event.getAuthentication().getPrincipal() instanceof OidcUser user)) return;
        var caller = PortalAccounts.Caller.from(user);
        String email = "";
        if (caller.emailVerified()) {
            try {
                email = Person.normalizeEmail(caller.email());
            } catch (IllegalArgumentException invalid) {
                // A missing or unusable claim also disables the previous address.
            }
        }
        em.createNativeQuery("""
                select set_config('ribolov.issuer', :issuer, true), set_config('ribolov.subject', :subject, true),
                       set_config('ribolov.verified_email', :email, true)
                """).setParameter("issuer", caller.issuer()).setParameter("subject", caller.subject())
                .setParameter("email", email).getSingleResult();
        em.createNativeQuery("select notifications.sync_contact()").getSingleResult();
    }
}
