package ba.ribolov.access.internal.application;

import ba.ribolov.access.api.AccessContextView;
import ba.ribolov.access.api.OperationalAccess;
import ba.ribolov.access.api.Role;
import ba.ribolov.access.model.RoleAssignment;
import jakarta.persistence.EntityManager;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Component
@Transactional(propagation = Propagation.MANDATORY)
class OperationalAccessService implements OperationalAccess {
    private final AccessContextService contexts;
    private final EntityManager em;
    private final boolean databaseContext;
    OperationalAccessService(AccessContextService contexts, EntityManager em,
            @Value("${ribolov.database.identity-context:true}") boolean databaseContext) {
        this.contexts = contexts; this.em = em; this.databaseContext = databaseContext;
    }

    public RoleAssignment require(Caller caller, UUID contextId, Set<Role> allowedRoles) {
        return requireScope(caller, contextId, allowedRoles).assignment();
    }

    public Scope requireScope(Caller caller, UUID contextId, Set<Role> allowedRoles) {
        if (caller == null || contextId == null) throw new AccessDeniedException("Odaberite aktivnu ulogu.");
        var context = contexts.require(caller.issuer(), caller.subject(), contextId);
        if (context.organization() == null || !allowedRoles.contains(context.role()))
            throw new AccessDeniedException("Izabrana uloga nema pristup ovoj evidenciji.");
        if (databaseContext) {
            // A separate setting keeps operational work from gaining administrative row policies.
            em.createNativeQuery("""
                    select set_config('ribolov.operation_assignment_id', :id, true), set_config('ribolov.assignment_id', '', true)
                    """).setParameter("id", contextId.toString()).getSingleResult();
        }
        var areas = context.areas().stream().map(AccessContextView.AreaView::id).collect(Collectors.toUnmodifiableSet());
        return new Scope(em.find(RoleAssignment.class, contextId), areas);
    }
}
