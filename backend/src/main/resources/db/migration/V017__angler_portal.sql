-- An angler sees their own permits in the portal (DOZ-13). The angler context is separate from the staff and warden
-- ones: the angler role chosen for the transaction reads only the permits of the person that the account represents
-- now, with what their documents and the bans in their coverage show, and writes nothing.

-- The person that the signed-in account represents now, while the account and the angler role chosen for this
-- transaction are in effect; null while the account represents no person.
CREATE FUNCTION people.angler_person() RETURNS uuid
LANGUAGE sql STABLE SECURITY DEFINER SET search_path = pg_catalog AS $$
    SELECT a.person_id
    FROM access.application_user u JOIN access.role_assignment r ON r.user_id = u.id
    JOIN people.person_account a ON a.user_id = u.id AND a.ended_at IS NULL
    WHERE u.issuer = current_setting('ribolov.issuer', true)
      AND u.subject = current_setting('ribolov.subject', true) AND u.active
      AND r.id = nullif(current_setting('ribolov.operation_assignment_id', true), '')::uuid
      AND r.role = 'ANGLER' AND r.organization_id IS NULL
      AND r.valid_from <= CURRENT_TIMESTAMP
      AND (r.valid_until IS NULL OR CURRENT_TIMESTAMP < r.valid_until)
      AND (r.revoked_at IS NULL OR CURRENT_TIMESTAMP < r.revoked_at)
$$;

-- The product version of a permit of the angler, with its coverage and terms.
CREATE FUNCTION permits.angler_version(target uuid) RETURNS boolean
LANGUAGE sql STABLE SECURITY DEFINER SET search_path = pg_catalog AS $$
    SELECT EXISTS (SELECT 1 FROM permits.permit p WHERE p.person_id = people.angler_person() AND p.product_version_id = target)
$$;

-- The association that issued a permit of the angler.
CREATE FUNCTION permits.angler_issuer(target uuid) RETURNS boolean
LANGUAGE sql STABLE SECURITY DEFINER SET search_path = pg_catalog AS $$
    SELECT EXISTS (SELECT 1 FROM permits.permit p WHERE p.person_id = people.angler_person() AND p.organization_id = target)
$$;

-- An area in the coverage of a permit of the angler.
CREATE FUNCTION permits.angler_area(target uuid) RETURNS boolean
LANGUAGE sql STABLE SECURITY DEFINER SET search_path = pg_catalog AS $$
    SELECT EXISTS (SELECT 1 FROM permits.permit p JOIN permits.product_version_area va ON va.version_id = p.product_version_id
        WHERE p.person_id = people.angler_person() AND va.area_id = target)
$$;

REVOKE ALL ON FUNCTION people.angler_person(), permits.angler_version(uuid), permits.angler_issuer(uuid),
    permits.angler_area(uuid) FROM PUBLIC;
GRANT EXECUTE ON FUNCTION people.angler_person(), permits.angler_version(uuid), permits.angler_issuer(uuid),
    permits.angler_area(uuid) TO ribolov_app;

CREATE POLICY person_angler_read ON people.person FOR SELECT TO ribolov_app
USING (id = people.angler_person());
CREATE POLICY permit_angler_read ON permits.permit FOR SELECT TO ribolov_app
USING (person_id = people.angler_person());
CREATE POLICY version_angler_read ON permits.product_version FOR SELECT TO ribolov_app
USING (permits.angler_version(id));
CREATE POLICY version_area_angler_read ON permits.product_version_area FOR SELECT TO ribolov_app
USING (permits.angler_version(version_id));
CREATE POLICY area_angler_read ON waters.fishing_area FOR SELECT TO ribolov_app
USING (permits.angler_area(id));
CREATE POLICY organization_angler_read ON organizations.organization FOR SELECT TO ribolov_app
USING (permits.angler_issuer(id));
-- The bans of an issuer in the coverage of the angler's permits, and the periods in which it manages those areas, which
-- limit its bans.
CREATE POLICY ban_angler_read ON rules.fishing_ban FOR SELECT TO ribolov_app
USING (permits.angler_issuer(organization_id) AND permits.angler_area(area_id));
CREATE POLICY jurisdiction_angler_read ON waters.area_jurisdiction FOR SELECT TO ribolov_app
USING (permits.angler_issuer(organization_id) AND permits.angler_area(area_id));
