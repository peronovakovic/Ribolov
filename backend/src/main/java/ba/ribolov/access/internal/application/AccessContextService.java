package ba.ribolov.access.internal.application;

import ba.ribolov.access.api.AccessContextView;
import ba.ribolov.access.api.Role;
import ba.ribolov.access.internal.domain.RoleAssignment;
import ba.ribolov.access.internal.domain.TerritorialAuthorization;
import ba.ribolov.waters.model.AreaJurisdiction;
import jakarta.persistence.EntityManager;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.stream.Stream;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@Transactional(readOnly = true)
public class AccessContextService {
    private final EntityManager entityManager;
    private final Clock clock;
    private final boolean databaseIdentityContext;

    public AccessContextService(EntityManager entityManager, Clock clock,
            @Value("${ribolov.database.identity-context:true}") boolean databaseIdentityContext) {
        this.entityManager = entityManager;
        this.clock = clock;
        this.databaseIdentityContext = databaseIdentityContext;
    }

    public List<AccessContextView> available(String issuer, String subject) {
        if (issuer == null || issuer.isBlank() || subject == null || subject.isBlank())
            throw new AccessDeniedException("Verified identity is required");
        if (databaseIdentityContext) {
            entityManager.createNativeQuery("""
                    select set_config('ribolov.issuer', :issuer, true),
                           set_config('ribolov.subject', :subject, true)
                    """).setParameter("issuer", issuer).setParameter("subject", subject).getSingleResult();
        }
        var now = clock.instant();
        var assignments = entityManager.createQuery("""
                select r from RoleAssignment r join fetch r.user u left join fetch r.organization o
                where u.issuer = :issuer and u.subject = :subject and u.active = true
                  and r.validFrom <= :now and (r.validUntil is null or r.validUntil > :now)
                  and (r.revokedAt is null or r.revokedAt > :now)
                  and (o is null or o.status = ba.ribolov.organizations.model.OrganizationStatus.ACTIVE)
                order by r.role, o.name, r.id
                """, RoleAssignment.class)
                .setParameter("issuer", issuer).setParameter("subject", subject)
                .setParameter("now", now).getResultList();
        var areas = wardenAreas(assignments, now);
        return assignments.stream().map(assignment -> view(assignment, areas.getOrDefault(assignment.getId(), List.of()))).toList();
    }

    /** Re-evaluate on every operation; knowing an assignment UUID does not grant access. */
    public AccessContextView require(String issuer, String subject, UUID assignmentId) {
        return available(issuer, subject).stream().filter(context -> context.id().equals(assignmentId))
                .findFirst().orElseThrow(() -> new AccessDeniedException("Access context is unavailable"));
    }

    /**
     * An area counts only while the authorization and the jurisdiction of the warden's own
     * association both include this moment; the role itself was already checked by the caller.
     */
    private Map<UUID, List<AccessContextView.AreaView>> wardenAreas(List<RoleAssignment> assignments, Instant now) {
        var wardens = assignments.stream().filter(assignment -> assignment.getRole() == Role.WARDEN).toList();
        var result = new HashMap<UUID, List<AccessContextView.AreaView>>();
        if (wardens.isEmpty()) return result;
        var rows = entityManager.createQuery("""
                select t, j from TerritorialAuthorization t join fetch t.area a join t.assignment r
                join AreaJurisdiction j on j.area = a and j.organization = r.organization
                where r in :wardens
                  and t.validFrom <= :now and (t.validUntil is null or t.validUntil > :now)
                  and (t.revokedAt is null or t.revokedAt > :now)
                  and j.validFrom <= :now and (j.validUntil is null or j.validUntil > :now)
                order by a.name, t.id
                """, Object[].class).setParameter("wardens", wardens).setParameter("now", now).getResultList();
        for (var row : rows) {
            var authorization = (TerritorialAuthorization) row[0];
            var jurisdiction = (AreaJurisdiction) row[1];
            var assignment = authorization.getAssignment();
            var until = Stream.of(authorization.getValidUntil(), jurisdiction.getValidUntil(), assignment.getValidUntil())
                    .filter(Objects::nonNull).min(Instant::compareTo).orElse(null);
            result.computeIfAbsent(assignment.getId(), id -> new ArrayList<>())
                    .add(new AccessContextView.AreaView(authorization.getArea().getId(), authorization.getArea().getName(), until));
        }
        return result;
    }

    private AccessContextView view(RoleAssignment assignment, List<AccessContextView.AreaView> areas) {
        var organization = assignment.getOrganization();
        return new AccessContextView(assignment.getId(), assignment.getRole(),
                organization == null ? null : new AccessContextView.OrganizationView(organization.getId(), organization.getName()),
                assignment.getValidFrom(), assignment.getValidUntil(), List.copyOf(areas));
    }
}
