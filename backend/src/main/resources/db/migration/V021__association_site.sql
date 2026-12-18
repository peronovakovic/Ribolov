-- The web site of an association: what any signed-in user may see of an active association, without any role in it.
-- That is its name, contact and emblem, the areas it manages now or will manage, the bans in them that have not ended,
-- its permit products in sale with their published versions, and its membership categories
-- in use with their prices. Nothing is written in this mode.
--
-- The application turns the mode on for one transaction (ribolov.site_reader = on) together with the caller's identity,
-- and with no role selected. Every policy below requires it, so an administrator, operator, warden or angler working
-- in their own role reads exactly what they read before.

CREATE FUNCTION access.site_reader() RETURNS boolean
LANGUAGE sql STABLE SECURITY DEFINER SET search_path = pg_catalog AS $$
    SELECT current_setting('ribolov.site_reader', true) IS NOT DISTINCT FROM 'on'
       AND coalesce(current_setting('ribolov.issuer', true), '') <> ''
       AND coalesce(current_setting('ribolov.subject', true), '') <> ''
       AND coalesce(current_setting('ribolov.assignment_id', true), '') = ''
       AND coalesce(current_setting('ribolov.operation_assignment_id', true), '') = ''
       -- A deactivated local account sees nothing; a signed-in user without one sees the public site.
       AND NOT EXISTS (SELECT 1 FROM access.application_user u WHERE u.issuer = current_setting('ribolov.issuer', true)
            AND u.subject = current_setting('ribolov.subject', true) AND NOT u.active)
$$;

-- An active association, whose site is shown.
CREATE FUNCTION organizations.site_association(target uuid) RETURNS boolean
LANGUAGE sql STABLE SECURITY DEFINER SET search_path = pg_catalog AS $$
    SELECT EXISTS (SELECT 1 FROM organizations.organization o WHERE o.id = target AND o.type = 'ASSOCIATION' AND o.status = 'ACTIVE')
$$;

-- An area that an active association manages now or will manage.
CREATE FUNCTION waters.site_area(target uuid) RETURNS boolean
LANGUAGE sql STABLE SECURITY DEFINER SET search_path = pg_catalog AS $$
    SELECT EXISTS (SELECT 1 FROM waters.area_jurisdiction j WHERE j.area_id = target
        AND (j.valid_until IS NULL OR j.valid_until > CURRENT_TIMESTAMP) AND organizations.site_association(j.organization_id))
$$;

-- A published version of a product in sale of an active association. Versions whose offer has ended stay visible, so
-- that the site picks the version offered on a day by the same rule as a permit request.
CREATE FUNCTION permits.site_version(target uuid) RETURNS boolean
LANGUAGE sql STABLE SECURITY DEFINER SET search_path = pg_catalog AS $$
    SELECT EXISTS (SELECT 1 FROM permits.product_version v JOIN permits.permit_product p ON p.id = v.product_id
        WHERE v.id = target AND v.published_at IS NOT NULL AND p.retired_at IS NULL
          AND organizations.site_association(p.organization_id))
$$;

-- A membership category in use of an active association.
CREATE FUNCTION membership.site_category(target uuid) RETURNS boolean
LANGUAGE sql STABLE SECURITY DEFINER SET search_path = pg_catalog AS $$
    SELECT EXISTS (SELECT 1 FROM membership.membership_category c WHERE c.id = target AND c.retired_at IS NULL
        AND organizations.site_association(c.organization_id))
$$;

REVOKE ALL ON FUNCTION access.site_reader(), organizations.site_association(uuid), waters.site_area(uuid),
    permits.site_version(uuid), membership.site_category(uuid) FROM PUBLIC;
GRANT EXECUTE ON FUNCTION access.site_reader(), organizations.site_association(uuid), waters.site_area(uuid),
    permits.site_version(uuid), membership.site_category(uuid) TO ribolov_app;

CREATE POLICY organization_site_read ON organizations.organization FOR SELECT TO ribolov_app
USING (access.site_reader() AND type = 'ASSOCIATION' AND status = 'ACTIVE');
CREATE POLICY emblem_site_read ON organizations.organization_emblem FOR SELECT TO ribolov_app
USING (access.site_reader() AND organizations.site_association(organization_id));

CREATE POLICY area_site_read ON waters.fishing_area FOR SELECT TO ribolov_app
USING (access.site_reader() AND waters.site_area(id));
CREATE POLICY jurisdiction_site_read ON waters.area_jurisdiction FOR SELECT TO ribolov_app
USING (access.site_reader() AND (valid_until IS NULL OR valid_until > CURRENT_TIMESTAMP)
    AND organizations.site_association(organization_id));

-- Bans that have not ended, of an active association; their effect is limited by its jurisdiction as everywhere else.
CREATE POLICY ban_site_read ON rules.fishing_ban FOR SELECT TO ribolov_app
USING (access.site_reader() AND (lifted_at IS NULL OR lifted_at > CURRENT_TIMESTAMP)
    AND (ends_at IS NULL OR ends_at > CURRENT_TIMESTAMP) AND organizations.site_association(organization_id));

CREATE POLICY product_site_read ON permits.permit_product FOR SELECT TO ribolov_app
USING (access.site_reader() AND retired_at IS NULL AND organizations.site_association(organization_id));
CREATE POLICY version_site_read ON permits.product_version FOR SELECT TO ribolov_app
USING (access.site_reader() AND permits.site_version(id));
CREATE POLICY version_area_site_read ON permits.product_version_area FOR SELECT TO ribolov_app
USING (access.site_reader() AND permits.site_version(version_id));

CREATE POLICY category_site_read ON membership.membership_category FOR SELECT TO ribolov_app
USING (access.site_reader() AND retired_at IS NULL AND organizations.site_association(organization_id));
CREATE POLICY fee_site_read ON membership.membership_fee FOR SELECT TO ribolov_app
USING (access.site_reader() AND membership.site_category(category_id));
