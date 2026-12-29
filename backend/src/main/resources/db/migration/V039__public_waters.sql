-- The guide belongs to one period of jurisdiction. No automatic publication or transfer to the next association.
CREATE TABLE waters.area_guide (
    id uuid PRIMARY KEY,
    version bigint NOT NULL DEFAULT 0,
    jurisdiction_id uuid NOT NULL UNIQUE REFERENCES waters.area_jurisdiction(id),
    title varchar(160) NOT NULL CHECK (btrim(title) <> ''),
    kind varchar(16) NOT NULL CHECK (kind IN ('RIVER','LAKE','REVIR','OTHER')),
    latitude double precision CHECK (latitude BETWEEN -85 AND 85),
    longitude double precision CHECK (longitude BETWEEN -180 AND 180),
    directions varchar(1000),
    rules varchar(4000) NOT NULL CHECK (btrim(rules) <> ''),
    published boolean NOT NULL DEFAULT false,
    CHECK ((latitude IS NULL) = (longitude IS NULL))
);
ALTER TABLE waters.area_guide ENABLE ROW LEVEL SECURITY;
REVOKE UPDATE, DELETE ON waters.area_guide FROM ribolov_app;
GRANT UPDATE(version,title,kind,latitude,longitude,directions,rules,published) ON waters.area_guide TO ribolov_app;

CREATE FUNCTION waters.guide_editor(target uuid) RETURNS boolean
LANGUAGE sql STABLE SECURITY DEFINER SET search_path = pg_catalog AS $$
    SELECT EXISTS (SELECT 1 FROM waters.area_jurisdiction j JOIN access.admin_context() c ON c.organization_id = j.organization_id
        WHERE j.id = target AND c.role = 'ASSOCIATION_ADMIN' AND j.valid_from <= CURRENT_TIMESTAMP
          AND (j.valid_until IS NULL OR j.valid_until > CURRENT_TIMESTAMP))
$$;

-- Explicit public read mode. Never borrow the signed-in site reader, staff roles or a portal identity.
CREATE FUNCTION waters.browsing() RETURNS boolean
LANGUAGE sql STABLE SET search_path = pg_catalog AS $$
    SELECT current_setting('ribolov.public_waters', true) IS NOT DISTINCT FROM 'on'
       AND coalesce(current_setting('ribolov.issuer', true),'') = ''
       AND coalesce(current_setting('ribolov.subject', true),'') = ''
       AND coalesce(current_setting('ribolov.assignment_id', true),'') = ''
       AND coalesce(current_setting('ribolov.operation_assignment_id', true),'') = ''
$$;

CREATE FUNCTION waters.listed(target_area uuid, issuer uuid) RETURNS boolean
LANGUAGE sql STABLE SECURITY DEFINER SET search_path = pg_catalog AS $$
    SELECT EXISTS (SELECT 1 FROM waters.area_guide g JOIN waters.area_jurisdiction j ON j.id = g.jurisdiction_id
        WHERE g.published AND (target_area IS NULL OR j.area_id = target_area)
          AND (issuer IS NULL OR j.organization_id = issuer) AND organizations.site_association(j.organization_id)
          AND j.valid_from <= CURRENT_TIMESTAMP AND (j.valid_until IS NULL OR j.valid_until > CURRENT_TIMESTAMP))
$$;

-- Do not shorten a multi-area product if part of its actual coverage is private.
CREATE FUNCTION permits.listed_coverage(target uuid) RETURNS boolean
LANGUAGE sql STABLE SECURITY DEFINER SET search_path = pg_catalog AS $$
    SELECT EXISTS (SELECT 1 FROM permits.product_version v JOIN permits.permit_product p ON p.id = v.product_id
        WHERE v.id = target AND v.published_at IS NOT NULL AND p.retired_at IS NULL
          AND NOT EXISTS (SELECT 1 FROM permits.product_version_area x WHERE x.version_id = v.id
            AND NOT waters.listed(x.area_id, p.organization_id)))
$$;

REVOKE ALL ON FUNCTION waters.guide_editor(uuid), waters.browsing(), waters.listed(uuid,uuid),
    permits.listed_coverage(uuid) FROM PUBLIC;
GRANT EXECUTE ON FUNCTION waters.guide_editor(uuid), waters.browsing(), waters.listed(uuid,uuid),
    permits.listed_coverage(uuid) TO ribolov_app;

CREATE POLICY guide_admin_read ON waters.area_guide FOR SELECT TO ribolov_app USING (waters.guide_editor(jurisdiction_id));
CREATE POLICY guide_admin_insert ON waters.area_guide FOR INSERT TO ribolov_app
    WITH CHECK (waters.guide_editor(jurisdiction_id) AND access.admin_is_fresh());
CREATE POLICY guide_admin_update ON waters.area_guide FOR UPDATE TO ribolov_app
    USING (waters.guide_editor(jurisdiction_id) AND access.admin_is_fresh())
    WITH CHECK (waters.guide_editor(jurisdiction_id) AND access.admin_is_fresh());

CREATE POLICY visitor_guides ON waters.area_guide FOR SELECT TO ribolov_app
    USING (waters.browsing() AND published AND EXISTS (SELECT 1 FROM waters.area_jurisdiction j
        WHERE j.id = jurisdiction_id AND j.valid_from <= CURRENT_TIMESTAMP AND (j.valid_until IS NULL OR j.valid_until > CURRENT_TIMESTAMP)));
CREATE POLICY visitor_area ON waters.fishing_area FOR SELECT TO ribolov_app
    USING (waters.browsing() AND waters.listed(id, NULL));
CREATE POLICY visitor_issuer ON organizations.organization FOR SELECT TO ribolov_app
    USING (waters.browsing() AND waters.listed(NULL, id));
CREATE POLICY visitor_jurisdiction ON waters.area_jurisdiction FOR SELECT TO ribolov_app
    USING (waters.browsing() AND waters.listed(area_id, organization_id));
CREATE POLICY visitor_ban ON rules.fishing_ban FOR SELECT TO ribolov_app
    USING (waters.browsing() AND waters.listed(area_id, organization_id)
        AND (lifted_at IS NULL OR lifted_at > CURRENT_TIMESTAMP) AND (ends_at IS NULL OR ends_at > CURRENT_TIMESTAMP));
CREATE POLICY visitor_product ON permits.permit_product FOR SELECT TO ribolov_app
    USING (waters.browsing() AND retired_at IS NULL AND waters.listed(NULL, organization_id));
CREATE POLICY visitor_version ON permits.product_version FOR SELECT TO ribolov_app
    USING (waters.browsing() AND permits.site_version(id) AND EXISTS (SELECT 1 FROM permits.permit_product p WHERE p.id = product_id));
CREATE POLICY visitor_coverage ON permits.product_version_area FOR SELECT TO ribolov_app
    USING (waters.browsing() AND permits.listed_coverage(version_id));
