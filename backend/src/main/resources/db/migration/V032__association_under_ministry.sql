-- An association belongs to a federation or, where there is none, directly to a ministry.
CREATE OR REPLACE FUNCTION organizations.check_affiliation_types() RETURNS trigger
LANGUAGE plpgsql SET search_path = pg_catalog AS $$
DECLARE child_type text; parent_type text;
BEGIN
    SELECT type INTO child_type FROM organizations.organization WHERE id = NEW.child_id;
    SELECT type INTO parent_type FROM organizations.organization WHERE id = NEW.parent_id;
    IF NOT ((child_type = 'FEDERATION' AND parent_type = 'MINISTRY')
         OR (child_type = 'ASSOCIATION' AND parent_type IN ('FEDERATION', 'MINISTRY'))) THEN
        RAISE EXCEPTION 'Invalid organization hierarchy' USING ERRCODE = '23514';
    END IF;
    RETURN NEW;
END $$;
