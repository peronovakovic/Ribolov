-- Full fishing bans (POD-06). The administrator of an association publishes a ban for an area the association manages
-- when the ban starts; a published ban never changes and can only be lifted once. The module rules gets its own schema.

CREATE SCHEMA IF NOT EXISTS rules;
GRANT USAGE ON SCHEMA rules TO ribolov_app;
ALTER DEFAULT PRIVILEGES IN SCHEMA rules GRANT SELECT, INSERT, UPDATE, DELETE ON TABLES TO ribolov_app;
ALTER DEFAULT PRIVILEGES IN SCHEMA rules GRANT USAGE, SELECT ON SEQUENCES TO ribolov_app;

-- A ban applies in [starts_at, ends_at), or until further notice when ends_at is null. Lifting ends it at lifted_at;
-- a ban lifted before it starts never applies. Either way it applies only while its association manages the area.
CREATE TABLE rules.fishing_ban (
    id uuid PRIMARY KEY,
    version bigint NOT NULL DEFAULT 0,
    area_id uuid NOT NULL,
    organization_id uuid NOT NULL,
    starts_at timestamptz NOT NULL,
    ends_at timestamptz,
    reason varchar(1000) NOT NULL CHECK (length(btrim(reason)) > 0),
    created_by_id uuid NOT NULL,
    created_at timestamptz NOT NULL,
    lifted_at timestamptz,
    lifted_by_id uuid,
    lift_reason varchar(1000) CHECK (length(btrim(lift_reason)) > 0),
    CONSTRAINT fk_ban_area FOREIGN KEY (area_id) REFERENCES waters.fishing_area(id),
    CONSTRAINT fk_ban_organization FOREIGN KEY (organization_id) REFERENCES organizations.organization(id),
    CONSTRAINT fk_ban_author FOREIGN KEY (created_by_id) REFERENCES access.role_assignment(id),
    CONSTRAINT fk_ban_lifted_by FOREIGN KEY (lifted_by_id) REFERENCES access.role_assignment(id),
    CONSTRAINT ck_ban_period CHECK (ends_at IS NULL OR ends_at > starts_at),
    CONSTRAINT ck_ban_lifting CHECK (num_nonnulls(lifted_at, lifted_by_id, lift_reason) IN (0, 3))
);
CREATE INDEX ix_ban_area ON rules.fishing_ban(area_id, starts_at);
CREATE INDEX ix_ban_organization ON rules.fishing_ban(organization_id, starts_at);
CREATE INDEX ix_ban_author ON rules.fishing_ban(created_by_id);
CREATE INDEX ix_ban_lifted_by ON rules.fishing_ban(lifted_by_id);

CREATE FUNCTION rules.check_ban() RETURNS trigger
LANGUAGE plpgsql SECURITY DEFINER SET search_path = pg_catalog AS $$
BEGIN
    IF TG_OP = 'INSERT' THEN
        -- Published by the administrator of an association, in their own name, not backdated, for an area that the
        -- association manages when the ban starts. The minute allows for the application clock.
        IF NEW.lifted_at IS NOT NULL OR NEW.starts_at < transaction_timestamp() - interval '1 minute'
           OR NOT EXISTS (SELECT 1 FROM access.role_assignment r JOIN organizations.organization o ON o.id = r.organization_id
                WHERE r.id = NEW.created_by_id AND r.organization_id = NEW.organization_id
                  AND r.role = 'ASSOCIATION_ADMIN' AND o.type = 'ASSOCIATION')
           OR (session_user = 'ribolov_app' AND NOT EXISTS (SELECT 1 FROM access.operational_context() c
                WHERE c.assignment_id = NEW.created_by_id))
           OR NOT EXISTS (SELECT 1 FROM waters.area_jurisdiction j WHERE j.area_id = NEW.area_id
                AND j.organization_id = NEW.organization_id AND j.valid_from <= NEW.starts_at
                AND (j.valid_until IS NULL OR j.valid_until > NEW.starts_at)) THEN
            RAISE EXCEPTION 'A ban is published by the administrator of the association that manages the area when it starts'
                USING ERRCODE = '23514';
        END IF;
        RETURN NEW;
    END IF;
    -- The only change is lifting, once, now, before the planned end, by an administrator of the association in their own name.
    IF OLD.lifted_at IS NOT NULL OR NEW.lifted_at IS NULL
       OR (NEW.id, NEW.area_id, NEW.organization_id, NEW.starts_at, NEW.ends_at, NEW.reason, NEW.created_by_id, NEW.created_at)
          IS DISTINCT FROM (OLD.id, OLD.area_id, OLD.organization_id, OLD.starts_at, OLD.ends_at, OLD.reason, OLD.created_by_id, OLD.created_at)
       OR NEW.lifted_at < transaction_timestamp() - interval '1 minute' OR NEW.lifted_at > clock_timestamp() + interval '1 minute'
       OR (OLD.ends_at IS NOT NULL AND NEW.lifted_at >= OLD.ends_at)
       OR NOT EXISTS (SELECT 1 FROM access.role_assignment r WHERE r.id = NEW.lifted_by_id
            AND r.organization_id = OLD.organization_id AND r.role = 'ASSOCIATION_ADMIN')
       OR (session_user = 'ribolov_app' AND NOT EXISTS (SELECT 1 FROM access.operational_context() c
            WHERE c.assignment_id = NEW.lifted_by_id)) THEN
        RAISE EXCEPTION 'A ban only changes by being lifted once' USING ERRCODE = '42501';
    END IF;
    RETURN NEW;
END $$;
CREATE TRIGGER check_ban BEFORE INSERT OR UPDATE ON rules.fishing_ban
FOR EACH ROW EXECUTE FUNCTION rules.check_ban();

ALTER TABLE rules.fishing_ban ENABLE ROW LEVEL SECURITY;

-- A ban is never deleted; lifting is its only change.
REVOKE UPDATE, DELETE ON rules.fishing_ban FROM ribolov_app;
GRANT UPDATE(lifted_at, lifted_by_id, lift_reason, version) ON rules.fishing_ban TO ribolov_app;

-- Staff of the association read its bans; only its administrator publishes and lifts them.
CREATE POLICY ban_read ON rules.fishing_ban FOR SELECT TO ribolov_app
USING (EXISTS (SELECT 1 FROM access.operational_context() c WHERE c.organization_id = fishing_ban.organization_id));
CREATE POLICY ban_insert ON rules.fishing_ban FOR INSERT TO ribolov_app
WITH CHECK (EXISTS (SELECT 1 FROM access.operational_context() c WHERE c.role = 'ASSOCIATION_ADMIN'
    AND c.organization_id = fishing_ban.organization_id AND c.assignment_id = fishing_ban.created_by_id));
CREATE POLICY ban_update ON rules.fishing_ban FOR UPDATE TO ribolov_app
USING (EXISTS (SELECT 1 FROM access.operational_context() c WHERE c.role = 'ASSOCIATION_ADMIN'
    AND c.organization_id = fishing_ban.organization_id))
WITH CHECK (EXISTS (SELECT 1 FROM access.operational_context() c WHERE c.role = 'ASSOCIATION_ADMIN'
    AND c.organization_id = fishing_ban.organization_id AND c.assignment_id = fishing_ban.lifted_by_id));
