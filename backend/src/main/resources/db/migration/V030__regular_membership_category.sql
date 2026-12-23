-- Every association has the category "Redovni član": made with the association, never retired. Other categories stay
-- the association's own choice. Administrators and wardens are not categories: regular members are invited to those roles.
ALTER TABLE membership.membership_category ADD COLUMN regular boolean NOT NULL DEFAULT false;
ALTER TABLE membership.membership_category ADD CONSTRAINT ck_category_regular_kept CHECK (NOT regular OR retired_at IS NULL);
CREATE UNIQUE INDEX uq_category_regular ON membership.membership_category(organization_id) WHERE regular;

-- An existing category of that name becomes the regular one; an association without it gets it.
UPDATE membership.membership_category c SET regular = true
WHERE c.retired_at IS NULL AND lower(c.name) = lower('Redovni član')
  AND c.id = (SELECT min(d.id::text)::uuid FROM membership.membership_category d
      WHERE d.organization_id = c.organization_id AND d.retired_at IS NULL AND lower(d.name) = lower('Redovni član'));
INSERT INTO membership.membership_category(id, organization_id, name, regular)
SELECT gen_random_uuid(), o.id, 'Redovni član', true FROM organizations.organization o
WHERE o.type = 'ASSOCIATION'
  AND NOT EXISTS (SELECT 1 FROM membership.membership_category c WHERE c.organization_id = o.id AND c.regular);

-- A new association gets the category at once; its administrator sets the price.
CREATE FUNCTION membership.add_regular_category() RETURNS trigger
LANGUAGE plpgsql SECURITY DEFINER SET search_path = pg_catalog AS $$
BEGIN
    IF NEW.type = 'ASSOCIATION' THEN
        INSERT INTO membership.membership_category(id, organization_id, name, regular)
        VALUES (gen_random_uuid(), NEW.id, 'Redovni član', true);
    END IF;
    RETURN NEW;
END $$;
REVOKE ALL ON FUNCTION membership.add_regular_category() FROM PUBLIC;
CREATE TRIGGER add_regular_category AFTER INSERT ON organizations.organization
FOR EACH ROW EXECUTE FUNCTION membership.add_regular_category();

-- The application never makes a category regular; only the trigger above does. The column is not granted for update.
CREATE OR REPLACE FUNCTION membership.check_category() RETURNS trigger
LANGUAGE plpgsql SECURITY DEFINER SET search_path = pg_catalog AS $$
BEGIN
    IF TG_OP = 'INSERT' AND NOT EXISTS (SELECT 1 FROM organizations.organization o
            WHERE o.id = NEW.organization_id AND o.type = 'ASSOCIATION') THEN
        RAISE EXCEPTION 'Only an association has membership categories' USING ERRCODE = '23514';
    END IF;
    -- Made by the trigger on a new association, this check runs nested in it; inserted directly it would not.
    IF TG_OP = 'INSERT' AND NEW.regular AND session_user = 'ribolov_app' AND pg_trigger_depth() < 2 THEN
        RAISE EXCEPTION 'The regular category comes with the association' USING ERRCODE = '42501';
    END IF;
    -- Retiring is final for the application account.
    IF TG_OP = 'UPDATE' AND session_user = 'ribolov_app' AND NEW.retired_at IS DISTINCT FROM OLD.retired_at
       AND (OLD.retired_at IS NOT NULL OR NEW.retired_at IS NULL) THEN
        RAISE EXCEPTION 'Invalid membership category change' USING ERRCODE = '42501';
    END IF;
    RETURN NEW;
END $$;

-- Test fixtures remove the associations they make; the application cannot delete an organization. A category that
-- holds prices or memberships still keeps its association from being deleted.
ALTER TABLE membership.membership_category DROP CONSTRAINT fk_category_organization;
ALTER TABLE membership.membership_category ADD CONSTRAINT fk_category_organization
    FOREIGN KEY (organization_id) REFERENCES organizations.organization(id) ON DELETE CASCADE;
