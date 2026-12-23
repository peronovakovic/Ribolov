-- An association's administrator may also invite another administrator of the same association. The role is still only
-- granted by accepting the invitation; granting or revoking an administrator's role directly stays with the system level.
CREATE FUNCTION access.admin_can_invite_role(target_role varchar, target_org uuid) RETURNS boolean
LANGUAGE sql STABLE SECURITY DEFINER SET search_path = pg_catalog AS $$
    SELECT access.admin_can_manage_role(target_role, target_org)
        OR EXISTS (SELECT 1 FROM access.admin_context() c
            WHERE c.role = 'ASSOCIATION_ADMIN' AND target_org = c.organization_id AND target_role = 'ASSOCIATION_ADMIN')
$$;
REVOKE ALL ON FUNCTION access.admin_can_invite_role(varchar, uuid) FROM PUBLIC;
GRANT EXECUTE ON FUNCTION access.admin_can_invite_role(varchar, uuid) TO ribolov_app;

DROP POLICY invitation_insert ON access.role_invitation;
CREATE POLICY invitation_insert ON access.role_invitation FOR INSERT TO ribolov_app
WITH CHECK (access.admin_is_fresh() AND access.admin_can_invite_role(role, organization_id)
 AND invited_by_id = nullif(current_setting('ribolov.assignment_id', true), '')::uuid);
DROP POLICY invitation_update ON access.role_invitation;
CREATE POLICY invitation_update ON access.role_invitation FOR UPDATE TO ribolov_app
USING ((access.admin_is_fresh() AND access.admin_can_invite_role(role, organization_id))
 OR access.invitation_recipient(id, false) OR current_setting('ribolov.invitation_worker', true) = 'true')
WITH CHECK ((access.admin_is_fresh() AND access.admin_can_invite_role(role, organization_id))
 OR access.invitation_recipient(id, false) OR current_setting('ribolov.invitation_worker', true) = 'true');

-- The invitation stays valid while its author may still invite to that role.
CREATE OR REPLACE FUNCTION access.invitation_author_valid(target uuid) RETURNS boolean
LANGUAGE sql STABLE SECURITY DEFINER SET search_path=pg_catalog AS $$
 SELECT EXISTS(SELECT 1 FROM access.role_invitation i
    JOIN access.role_assignment r ON r.id=i.invited_by_id JOIN access.application_user u ON u.id=r.user_id
    JOIN organizations.organization o ON o.id=i.organization_id
    WHERE i.id=target AND u.active AND o.status='ACTIVE'
      AND r.valid_from<=CURRENT_TIMESTAMP AND (r.valid_until IS NULL OR CURRENT_TIMESTAMP<r.valid_until)
      AND (r.revoked_at IS NULL OR CURRENT_TIMESTAMP<r.revoked_at)
      AND ((r.role='SYSTEM_ADMIN' AND i.role IN ('MINISTRY_ANALYST','FEDERATION_ANALYST','ASSOCIATION_ADMIN'))
       OR (r.role='ASSOCIATION_ADMIN' AND r.organization_id=i.organization_id AND i.role IN ('OPERATOR','WARDEN','ASSOCIATION_ADMIN'))))
$$;
