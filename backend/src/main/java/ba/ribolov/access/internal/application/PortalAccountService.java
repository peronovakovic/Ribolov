package ba.ribolov.access.internal.application;

import ba.ribolov.access.api.PortalAccounts;
import ba.ribolov.access.api.ReauthenticationRequired;
import ba.ribolov.access.api.Role;
import ba.ribolov.access.internal.domain.RoleInvitation;
import ba.ribolov.access.model.ApplicationUser;
import ba.ribolov.access.model.RoleAssignment;
import jakarta.persistence.EntityManager;
import java.time.Clock;
import java.time.Instant;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Component
@Transactional(propagation = Propagation.MANDATORY)
class PortalAccountService implements PortalAccounts {
    private final EntityManager em;
    private final Clock clock;
    private final boolean databaseContext;
    PortalAccountService(EntityManager em, Clock clock,
            @Value("${ribolov.database.identity-context:true}") boolean databaseContext) {
        this.em = em; this.clock = clock; this.databaseContext = databaseContext;
    }

    public String requireVerified(Caller caller) {
        if (caller == null || caller.issuer() == null || caller.issuer().isBlank() || caller.subject() == null || caller.subject().isBlank())
            throw new AccessDeniedException("Identitet nije potvrđen.");
        var now = clock.instant();
        if (!"2".equals(caller.acr()) || caller.authenticatedAt() == null
                || caller.authenticatedAt().isBefore(now.minusSeconds(300)) || caller.authenticatedAt().isAfter(now.plusSeconds(30)))
            throw new ReauthenticationRequired();
        if (!caller.emailVerified()) throw new AccessDeniedException("Prvo potvrdite adresu e-pošte u sistemu za prijavu.");
        String email = RoleInvitation.normalizeEmail(caller.email());
        if (databaseContext) {
            // No role is selected: both role settings are cleared so only this identity counts.
            em.createNativeQuery("""
                    select set_config('ribolov.issuer', :issuer, true), set_config('ribolov.subject', :subject, true),
                           set_config('ribolov.verified_email', :email, true), set_config('ribolov.acr', '2', true),
                           set_config('ribolov.auth_time', :time, true), set_config('ribolov.assignment_id', '', true),
                           set_config('ribolov.operation_assignment_id', '', true), set_config('ribolov.invitation_hash', '', true)
                    """).setParameter("issuer", caller.issuer()).setParameter("subject", caller.subject()).setParameter("email", email)
                    .setParameter("time", Long.toString(caller.authenticatedAt().getEpochSecond())).getSingleResult();
        }
        return email;
    }

    public RoleAssignment ensureAngler(Caller caller, Instant now) {
        // Serialize creation of the same issuer/subject across simultaneous requests.
        if (databaseContext) em.createNativeQuery("select pg_advisory_xact_lock(hashtextextended(:identity, 0))")
                .setParameter("identity", caller.issuer() + "\n" + caller.subject()).getSingleResult();
        var matches = em.createQuery("select u from ApplicationUser u where u.issuer = :issuer and u.subject = :subject", ApplicationUser.class)
                .setParameter("issuer", caller.issuer()).setParameter("subject", caller.subject()).getResultList();
        ApplicationUser user;
        if (matches.isEmpty()) {
            user = new ApplicationUser(caller.issuer(), caller.subject());
            user.updateProfile(caller.displayName() == null || caller.displayName().isBlank() ? caller.email() : caller.displayName(), true);
            em.persist(user);
            em.flush();
        } else {
            user = matches.getFirst();
            if (!user.isActive()) throw new AccessDeniedException("Nalog nije aktivan.");
        }
        var existing = em.createQuery("select r from RoleAssignment r where r.user = :user and r.role = :role and r.revokedAt is null"
                        + " and r.validFrom <= :now and (r.validUntil is null or r.validUntil > :now) order by r.validFrom", RoleAssignment.class)
                .setParameter("user", user).setParameter("role", Role.ANGLER).setParameter("now", now).getResultList();
        if (!existing.isEmpty()) return existing.getFirst();
        var assignment = new RoleAssignment(user, Role.ANGLER, null, now, null);
        em.persist(assignment);
        em.flush();
        return assignment;
    }
}
