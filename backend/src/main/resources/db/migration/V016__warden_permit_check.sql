-- A warden checks permits of its association on the water (PRO-01, PRO-02, API-02). The warden context is separate
-- from the staff one, so a warden never gains the row policies of the association's records: it reads only what a
-- check shows, and writes nothing. The application limits the check to a number, an area assigned to the warden and
-- the moment of the check.

-- The warden assignment chosen for this transaction, while the role, the association and at least one area are in
-- effect: a warden without an area checks nothing.
CREATE FUNCTION access.warden_context()
RETURNS TABLE(user_id uuid, assignment_id uuid, organization_id uuid)
LANGUAGE sql STABLE SECURITY DEFINER SET search_path = pg_catalog AS $$
    SELECT u.id, r.id, r.organization_id
    FROM access.application_user u JOIN access.role_assignment r ON r.user_id = u.id
    JOIN organizations.organization o ON o.id = r.organization_id
    WHERE u.issuer = current_setting('ribolov.issuer', true)
      AND u.subject = current_setting('ribolov.subject', true) AND u.active
      AND r.id = nullif(current_setting('ribolov.operation_assignment_id', true), '')::uuid
      AND r.role = 'WARDEN'
      AND r.valid_from <= CURRENT_TIMESTAMP
      AND (r.valid_until IS NULL OR CURRENT_TIMESTAMP < r.valid_until)
      AND (r.revoked_at IS NULL OR CURRENT_TIMESTAMP < r.revoked_at)
      AND o.status = 'ACTIVE' AND o.type = 'ASSOCIATION'
      AND EXISTS (SELECT 1 FROM access.territorial_authorization t
          WHERE t.assignment_id = r.id AND access.own_effective_area(t.area_id, r.organization_id))
$$;

-- A published version of a product of the warden's association, with its coverage, as a permit names it.
CREATE FUNCTION permits.warden_version(target uuid) RETURNS boolean
LANGUAGE sql STABLE SECURITY DEFINER SET search_path = pg_catalog AS $$
    SELECT EXISTS (SELECT 1 FROM access.warden_context() c
        JOIN permits.permit_product p ON p.organization_id = c.organization_id
        JOIN permits.product_version v ON v.product_id = p.id
        WHERE v.id = target AND v.published_at IS NOT NULL)
$$;

-- The holder of a permit of the warden's association, for identification; not the other people the association keeps.
CREATE FUNCTION permits.warden_holder(target uuid) RETURNS boolean
LANGUAGE sql STABLE SECURITY DEFINER SET search_path = pg_catalog AS $$
    SELECT EXISTS (SELECT 1 FROM access.warden_context() c
        JOIN permits.permit p ON p.organization_id = c.organization_id WHERE p.person_id = target)
$$;

-- An area the warden's association manages or managed, to name the coverage of its permits.
CREATE FUNCTION waters.warden_area(target uuid) RETURNS boolean
LANGUAGE sql STABLE SECURITY DEFINER SET search_path = pg_catalog AS $$
    SELECT EXISTS (SELECT 1 FROM access.warden_context() c
        JOIN waters.area_jurisdiction j ON j.organization_id = c.organization_id WHERE j.area_id = target)
$$;

REVOKE ALL ON FUNCTION access.warden_context(), permits.warden_version(uuid), permits.warden_holder(uuid),
    waters.warden_area(uuid) FROM PUBLIC;
GRANT EXECUTE ON FUNCTION access.warden_context(), permits.warden_version(uuid), permits.warden_holder(uuid),
    waters.warden_area(uuid) TO ribolov_app;

CREATE POLICY permit_warden_read ON permits.permit FOR SELECT TO ribolov_app
USING (EXISTS (SELECT 1 FROM access.warden_context() c WHERE c.organization_id = permit.organization_id));
CREATE POLICY version_warden_read ON permits.product_version FOR SELECT TO ribolov_app
USING (permits.warden_version(id));
CREATE POLICY version_area_warden_read ON permits.product_version_area FOR SELECT TO ribolov_app
USING (permits.warden_version(version_id));
CREATE POLICY person_warden_read ON people.person FOR SELECT TO ribolov_app
USING (permits.warden_holder(id));
CREATE POLICY area_warden_read ON waters.fishing_area FOR SELECT TO ribolov_app
USING (waters.warden_area(id));
-- The bans of the association are the only ones in effect in the areas it manages.
CREATE POLICY ban_warden_read ON rules.fishing_ban FOR SELECT TO ribolov_app
USING (EXISTS (SELECT 1 FROM access.warden_context() c WHERE c.organization_id = fishing_ban.organization_id));
