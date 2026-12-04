-- Fishing areas, association jurisdiction over them and warden territorial authorizations.
-- Geometry, waters, publication and rules arrive with the area registry; this migration adds only
-- what an authorization needs to reference.
CREATE TABLE waters.fishing_area (
    id uuid PRIMARY KEY,
    version bigint NOT NULL DEFAULT 0,
    name varchar(240) NOT NULL CHECK (length(btrim(name)) > 0)
);

CREATE TABLE waters.area_jurisdiction (
    id uuid PRIMARY KEY,
    version bigint NOT NULL DEFAULT 0,
    area_id uuid NOT NULL,
    organization_id uuid NOT NULL,
    valid_from timestamptz NOT NULL,
    valid_until timestamptz,
    basis varchar(500) NOT NULL CHECK (length(btrim(basis)) > 0),
    CONSTRAINT fk_jurisdiction_area FOREIGN KEY (area_id) REFERENCES waters.fishing_area(id),
    CONSTRAINT fk_jurisdiction_organization FOREIGN KEY (organization_id) REFERENCES organizations.organization(id),
    CONSTRAINT ck_jurisdiction_period CHECK (valid_until IS NULL OR valid_until > valid_from),
    -- One association manages an area at any moment.
    CONSTRAINT ex_jurisdiction_period EXCLUDE USING gist
        (area_id WITH =, tstzrange(valid_from, valid_until, '[)') WITH &&)
);
CREATE INDEX ix_jurisdiction_organization ON waters.area_jurisdiction(organization_id);

CREATE TABLE access.territorial_authorization (
    id uuid PRIMARY KEY,
    version bigint NOT NULL DEFAULT 0,
    assignment_id uuid NOT NULL,
    area_id uuid NOT NULL,
    valid_from timestamptz NOT NULL,
    valid_until timestamptz,
    revoked_at timestamptz,
    CONSTRAINT fk_territory_assignment FOREIGN KEY (assignment_id) REFERENCES access.role_assignment(id),
    CONSTRAINT fk_territory_area FOREIGN KEY (area_id) REFERENCES waters.fishing_area(id),
    CONSTRAINT ck_territory_period CHECK (valid_until IS NULL OR valid_until > valid_from),
    CONSTRAINT ex_territory_period EXCLUDE USING gist
        (assignment_id WITH =, area_id WITH =, tstzrange(valid_from, valid_until, '[)') WITH &&)
        WHERE (revoked_at IS NULL)
);
CREATE INDEX ix_territory_area ON access.territorial_authorization(area_id);

ALTER TABLE access.administration_event
    ADD COLUMN area_id uuid REFERENCES waters.fishing_area(id),
    ADD COLUMN jurisdiction_id uuid REFERENCES waters.area_jurisdiction(id),
    ADD COLUMN territorial_authorization_id uuid REFERENCES access.territorial_authorization(id);

-- Structural invariants hold for every account, including migrations and operations.
CREATE FUNCTION waters.check_jurisdiction() RETURNS trigger
LANGUAGE plpgsql SECURITY DEFINER SET search_path = pg_catalog AS $$
BEGIN
    IF TG_OP = 'INSERT' AND NOT EXISTS (SELECT 1 FROM organizations.organization o
            WHERE o.id = NEW.organization_id AND o.type = 'ASSOCIATION') THEN
        RAISE EXCEPTION 'Only an association can hold area jurisdiction' USING ERRCODE = '23514';
    END IF;
    -- The application may only shorten a period; history is never extended or reopened.
    IF TG_OP = 'UPDATE' AND session_user = 'ribolov_app' AND NEW.valid_until IS DISTINCT FROM OLD.valid_until
       AND (NEW.valid_until IS NULL OR (OLD.valid_until IS NOT NULL AND NEW.valid_until > OLD.valid_until)) THEN
        RAISE EXCEPTION 'Jurisdiction period can only be shortened' USING ERRCODE = '42501';
    END IF;
    RETURN NEW;
END $$;
CREATE TRIGGER check_jurisdiction BEFORE INSERT OR UPDATE ON waters.area_jurisdiction
FOR EACH ROW EXECUTE FUNCTION waters.check_jurisdiction();

CREATE FUNCTION access.check_territorial_authorization() RETURNS trigger
LANGUAGE plpgsql SECURITY DEFINER SET search_path = pg_catalog AS $$
BEGIN
    IF TG_OP = 'INSERT' AND NOT EXISTS (SELECT 1 FROM access.role_assignment r
            WHERE r.id = NEW.assignment_id AND r.role = 'WARDEN') THEN
        RAISE EXCEPTION 'Territorial authorization requires a warden assignment' USING ERRCODE = '23514';
    END IF;
    -- A revocation is final for the application account.
    IF TG_OP = 'UPDATE' AND session_user = 'ribolov_app' AND NEW.revoked_at IS DISTINCT FROM OLD.revoked_at
       AND (OLD.revoked_at IS NOT NULL OR NEW.revoked_at IS NULL) THEN
        RAISE EXCEPTION 'Invalid territorial authorization revocation' USING ERRCODE = '42501';
    END IF;
    RETURN NEW;
END $$;
CREATE TRIGGER check_territorial_authorization BEFORE INSERT OR UPDATE ON access.territorial_authorization
FOR EACH ROW EXECUTE FUNCTION access.check_territorial_authorization();

-- The caller's own active warden assignment; used outside the administrative context.
CREATE FUNCTION access.own_warden_assignment(target uuid) RETURNS boolean
LANGUAGE sql STABLE SECURITY DEFINER SET search_path = pg_catalog AS $$
    SELECT EXISTS (SELECT 1 FROM access.application_user u
        JOIN access.role_assignment r ON r.user_id = u.id
        JOIN organizations.organization o ON o.id = r.organization_id
        WHERE r.id = target AND r.role = 'WARDEN' AND u.active AND o.status = 'ACTIVE'
          AND u.issuer = current_setting('ribolov.issuer', true)
          AND u.subject = current_setting('ribolov.subject', true)
          AND r.valid_from <= CURRENT_TIMESTAMP
          AND (r.valid_until IS NULL OR CURRENT_TIMESTAMP < r.valid_until)
          AND (r.revoked_at IS NULL OR CURRENT_TIMESTAMP < r.revoked_at))
$$;

-- An area is visible to a warden only while the authorization, the role and the jurisdiction
-- of the warden's association are all in effect.
CREATE FUNCTION access.own_effective_area(target_area uuid, target_organization uuid DEFAULT NULL) RETURNS boolean
LANGUAGE sql STABLE SECURITY DEFINER SET search_path = pg_catalog AS $$
    SELECT EXISTS (SELECT 1 FROM access.territorial_authorization t
        JOIN access.role_assignment r ON r.id = t.assignment_id
        JOIN waters.area_jurisdiction j ON j.area_id = t.area_id AND j.organization_id = r.organization_id
        WHERE t.area_id = target_area AND access.own_warden_assignment(t.assignment_id)
          AND (target_organization IS NULL OR r.organization_id = target_organization)
          AND t.valid_from <= CURRENT_TIMESTAMP
          AND (t.valid_until IS NULL OR CURRENT_TIMESTAMP < t.valid_until)
          AND (t.revoked_at IS NULL OR CURRENT_TIMESTAMP < t.revoked_at)
          AND j.valid_from <= CURRENT_TIMESTAMP
          AND (j.valid_until IS NULL OR CURRENT_TIMESTAMP < j.valid_until))
$$;

CREATE FUNCTION access.admin_can_read_area(target_area uuid) RETURNS boolean
LANGUAGE sql STABLE SECURITY DEFINER SET search_path = pg_catalog AS $$
    SELECT EXISTS (SELECT 1 FROM access.admin_context() c WHERE c.role = 'SYSTEM_ADMIN'
        OR EXISTS (SELECT 1 FROM waters.area_jurisdiction j
            WHERE j.area_id = target_area AND j.organization_id = c.organization_id))
$$;

-- Only the administrator of the warden's own association manages territorial authorizations.
CREATE FUNCTION access.admin_manages_warden(target_assignment uuid) RETURNS boolean
LANGUAGE sql STABLE SECURITY DEFINER SET search_path = pg_catalog AS $$
    SELECT EXISTS (SELECT 1 FROM access.admin_context() c
        JOIN access.role_assignment r ON r.id = target_assignment
        WHERE c.role = 'ASSOCIATION_ADMIN' AND r.role = 'WARDEN' AND r.organization_id = c.organization_id)
$$;

CREATE FUNCTION access.admin_can_grant_territory(target_assignment uuid, target_area uuid, starts timestamptz) RETURNS boolean
LANGUAGE sql STABLE SECURITY DEFINER SET search_path = pg_catalog AS $$
    SELECT access.admin_manages_warden(target_assignment) AND EXISTS (
        SELECT 1 FROM access.role_assignment r
        JOIN waters.area_jurisdiction j ON j.organization_id = r.organization_id AND j.area_id = target_area
        WHERE r.id = target_assignment AND r.revoked_at IS NULL
          AND r.valid_from <= starts AND (r.valid_until IS NULL OR starts < r.valid_until)
          AND j.valid_from <= starts AND (j.valid_until IS NULL OR starts < j.valid_until))
$$;

REVOKE ALL ON FUNCTION access.own_warden_assignment(uuid), access.own_effective_area(uuid, uuid),
    access.admin_can_read_area(uuid), access.admin_manages_warden(uuid),
    access.admin_can_grant_territory(uuid, uuid, timestamptz) FROM PUBLIC;
GRANT EXECUTE ON FUNCTION access.own_warden_assignment(uuid), access.own_effective_area(uuid, uuid),
    access.admin_can_read_area(uuid), access.admin_manages_warden(uuid),
    access.admin_can_grant_territory(uuid, uuid, timestamptz) TO ribolov_app;

ALTER TABLE waters.fishing_area ENABLE ROW LEVEL SECURITY;
ALTER TABLE waters.area_jurisdiction ENABLE ROW LEVEL SECURITY;
ALTER TABLE access.territorial_authorization ENABLE ROW LEVEL SECURITY;

-- History is preserved: no deletes, and updates only on the columns a use case may change.
REVOKE UPDATE, DELETE ON waters.fishing_area, waters.area_jurisdiction, access.territorial_authorization FROM ribolov_app;
GRANT UPDATE(name, version) ON waters.fishing_area TO ribolov_app;
GRANT UPDATE(valid_until, version) ON waters.area_jurisdiction TO ribolov_app;
GRANT UPDATE(revoked_at, version) ON access.territorial_authorization TO ribolov_app;

CREATE POLICY area_read ON waters.fishing_area FOR SELECT TO ribolov_app
USING (access.admin_can_read_area(id) OR access.own_effective_area(id));
CREATE POLICY area_insert ON waters.fishing_area FOR INSERT TO ribolov_app
WITH CHECK (access.admin_is_system() AND access.admin_is_fresh());
CREATE POLICY area_update ON waters.fishing_area FOR UPDATE TO ribolov_app
USING (access.admin_is_system() AND access.admin_is_fresh())
WITH CHECK (access.admin_is_system() AND access.admin_is_fresh());

CREATE POLICY jurisdiction_read ON waters.area_jurisdiction FOR SELECT TO ribolov_app
USING (EXISTS (SELECT 1 FROM access.admin_context() c
        WHERE c.role = 'SYSTEM_ADMIN' OR c.organization_id = area_jurisdiction.organization_id)
    OR access.own_effective_area(area_id, organization_id));
CREATE POLICY jurisdiction_insert ON waters.area_jurisdiction FOR INSERT TO ribolov_app
WITH CHECK (access.admin_is_system() AND access.admin_is_fresh());
CREATE POLICY jurisdiction_update ON waters.area_jurisdiction FOR UPDATE TO ribolov_app
USING (access.admin_is_system() AND access.admin_is_fresh())
WITH CHECK (access.admin_is_system() AND access.admin_is_fresh());

CREATE POLICY territory_read ON access.territorial_authorization FOR SELECT TO ribolov_app
USING (access.admin_is_system() OR access.admin_manages_warden(assignment_id)
    OR access.own_warden_assignment(assignment_id));
CREATE POLICY territory_insert ON access.territorial_authorization FOR INSERT TO ribolov_app
WITH CHECK (access.admin_is_fresh() AND revoked_at IS NULL
    AND access.admin_can_grant_territory(assignment_id, area_id, valid_from));
CREATE POLICY territory_update ON access.territorial_authorization FOR UPDATE TO ribolov_app
USING (access.admin_is_fresh() AND access.admin_manages_warden(assignment_id))
WITH CHECK (access.admin_is_fresh() AND access.admin_manages_warden(assignment_id));
