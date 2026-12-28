package ba.ribolov.access.internal.application;

import ba.ribolov.access.api.PortalAccounts;
import ba.ribolov.access.api.Role;
import ba.ribolov.access.internal.domain.RoleInvitation;
import ba.ribolov.access.model.ApplicationUser;
import ba.ribolov.access.model.RoleAssignment;
import jakarta.persistence.EntityManager;
import java.time.Instant;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Component
@Transactional(propagation = Propagation.MANDATORY)
class PortalAccountService implements PortalAccounts {
    private final EntityManager em;
    private final AccessContextService contexts;
    private final boolean databaseContext;
    PortalAccountService(EntityManager em, AccessContextService contexts,
            @Value("${ribolov.database.identity-context:true}") boolean databaseContext) {
        this.em = em; this.contexts = contexts; this.databaseContext = databaseContext;
    }

    public RoleAssignment requireAngler(Caller caller, UUID contextId) {
        if (caller == null || contextId == null) throw new AccessDeniedException("Odaberite aktivnu ulogu.");
        var context = contexts.require(caller.issuer(), caller.subject(), contextId);
        if (context.role() != Role.ANGLER) throw new AccessDeniedException("Izabrana uloga nema pristup ovoj evidenciji.");
        if (databaseContext) {
            // The angler role is the operation of this transaction; no administrative role, address or link counts.
            em.createNativeQuery("""
                    select set_config('ribolov.operation_assignment_id', :id, true), set_config('ribolov.assignment_id', '', true),
                           set_config('ribolov.verified_email', '', true), set_config('ribolov.auth_time', '', true),
                           set_config('ribolov.invitation_hash', '', true), set_config('ribolov.account_invitation_hash', '', true)
                    """).setParameter("id", contextId.toString()).getSingleResult();
        }
        return em.find(RoleAssignment.class, contextId);
    }

    public String requireVerified(Caller caller) {
        if (caller == null || caller.issuer() == null || caller.issuer().isBlank() || caller.subject() == null || caller.subject().isBlank())
            throw new AccessDeniedException("Identitet nije potvrđen.");
        if (!caller.emailVerified()) throw new AccessDeniedException("Prvo potvrdite adresu e-pošte u sistemu za prijavu.");
        String email = RoleInvitation.normalizeEmail(caller.email());
        if (databaseContext) {
            // No role is selected: both role settings are cleared so only this identity counts.
            em.createNativeQuery("""
                    select set_config('ribolov.issuer', :issuer, true), set_config('ribolov.subject', :subject, true),
                           set_config('ribolov.verified_email', :email, true), set_config('ribolov.auth_time', '', true),
                           set_config('ribolov.assignment_id', '', true), set_config('ribolov.operation_assignment_id', '', true),
                           set_config('ribolov.invitation_hash', '', true)
                    """).setParameter("issuer", caller.issuer()).setParameter("subject", caller.subject()).setParameter("email", email)
                    .getSingleResult();
        }
        return email;
    }

    public String requireSelfRegistration(Caller caller) {
        String email = requireVerified(caller);
        if (databaseContext) em.createNativeQuery("""
                select set_config('ribolov.self_registration', 'on', true), set_config('ribolov.own_account', '', true),
                       set_config('ribolov.site_reader', '', true), set_config('ribolov.account_invitation_hash', '', true)
                """).getSingleResult();
        return email;
    }

    public void requireSiteReader(Caller caller) {
        if (caller == null || caller.issuer() == null || caller.issuer().isBlank() || caller.subject() == null || caller.subject().isBlank())
            throw new AccessDeniedException("Identitet nije potvrđen.");
        if (databaseContext) {
            // No role, address or link counts: only the identity and the site mode of this transaction.
            em.createNativeQuery("""
                    select set_config('ribolov.issuer', :issuer, true), set_config('ribolov.subject', :subject, true),
                           set_config('ribolov.site_reader', 'on', true), set_config('ribolov.own_account', '', true),
                           set_config('ribolov.verified_email', '', true),
                           set_config('ribolov.auth_time', '', true), set_config('ribolov.assignment_id', '', true),
                           set_config('ribolov.operation_assignment_id', '', true), set_config('ribolov.invitation_hash', '', true),
                           set_config('ribolov.account_invitation_hash', '', true)
                    """).setParameter("issuer", caller.issuer()).setParameter("subject", caller.subject()).getSingleResult();
        }
        // A deactivated local account is refused by the row policies of the site, which then show it nothing.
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
        // PostgreSQL checks valid_from against its own transaction start. A JVM clock can lag that
        // timestamp by a few milliseconds, especially when registering immediately after sign-in.
        var validFrom = databaseContext
                ? (Instant) em.createNativeQuery("select clock_timestamp()", Instant.class).getSingleResult()
                : now;
        var assignment = new RoleAssignment(user, Role.ANGLER, null, validFrom, null);
        em.persist(assignment);
        em.flush();
        return assignment;
    }
}
