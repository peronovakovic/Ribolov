-- Membership: categories of an association with a dated price list, and memberships of the people it keeps.
CREATE TABLE membership.membership_category (
    id uuid PRIMARY KEY,
    version bigint NOT NULL DEFAULT 0,
    organization_id uuid NOT NULL,
    name varchar(100) NOT NULL CHECK (length(btrim(name)) > 0),
    -- A retired category takes no new requests and prices; memberships that use it keep it.
    retired_at timestamptz,
    CONSTRAINT fk_category_organization FOREIGN KEY (organization_id) REFERENCES organizations.organization(id)
);
CREATE INDEX ix_category_organization ON membership.membership_category(organization_id);
CREATE UNIQUE INDEX uq_category_name ON membership.membership_category(organization_id, lower(name)) WHERE retired_at IS NULL;

-- One row is one version of the price list. It applies to memberships that start on valid_from
-- or later, until the next row of the same category. Amounts are in BAM.
CREATE TABLE membership.membership_fee (
    id uuid PRIMARY KEY,
    version bigint NOT NULL DEFAULT 0,
    category_id uuid NOT NULL,
    valid_from date NOT NULL,
    amount numeric(10,2) NOT NULL CHECK (amount > 0),
    created_by_id uuid NOT NULL,
    created_at timestamptz NOT NULL,
    CONSTRAINT fk_fee_category FOREIGN KEY (category_id) REFERENCES membership.membership_category(id),
    CONSTRAINT fk_fee_author FOREIGN KEY (created_by_id) REFERENCES access.role_assignment(id),
    CONSTRAINT uq_fee_start UNIQUE (category_id, valid_from)
);

CREATE TABLE membership.membership (
    id uuid PRIMARY KEY,
    version bigint NOT NULL DEFAULT 0,
    person_id uuid NOT NULL,
    organization_id uuid NOT NULL,
    category_id uuid NOT NULL,
    -- The price list version the request was made under; a later price change does not touch it.
    fee_id uuid NOT NULL,
    -- The period is [start_date, end_date): the end date is the first day that is not covered.
    start_date date NOT NULL,
    end_date date NOT NULL,
    status varchar(20) NOT NULL CHECK (status IN ('REQUESTED', 'APPROVED', 'SUSPENDED', 'REJECTED', 'CANCELLED', 'TERMINATED')),
    note varchar(1000),
    requested_by_id uuid NOT NULL,
    requested_at timestamptz NOT NULL,
    CONSTRAINT fk_membership_person FOREIGN KEY (person_id) REFERENCES people.person(id),
    CONSTRAINT fk_membership_organization FOREIGN KEY (organization_id) REFERENCES organizations.organization(id),
    CONSTRAINT fk_membership_category FOREIGN KEY (category_id) REFERENCES membership.membership_category(id),
    CONSTRAINT fk_membership_fee FOREIGN KEY (fee_id) REFERENCES membership.membership_fee(id),
    CONSTRAINT fk_membership_author FOREIGN KEY (requested_by_id) REFERENCES access.role_assignment(id),
    CONSTRAINT ck_membership_period CHECK (end_date > start_date),
    -- Approved and suspended memberships of one person in one association never overlap.
    CONSTRAINT ex_membership_period EXCLUDE USING gist
        (person_id WITH =, organization_id WITH =, daterange(start_date, end_date, '[)') WITH &&)
        WHERE (status IN ('APPROVED', 'SUSPENDED'))
);
CREATE INDEX ix_membership_organization ON membership.membership(organization_id, status);
CREATE INDEX ix_membership_person ON membership.membership(person_id);
CREATE INDEX ix_membership_fee ON membership.membership(fee_id);

-- Insert-only history of the price list and of every membership status change.
CREATE TABLE membership.membership_event (
    id uuid PRIMARY KEY,
    occurred_at timestamptz NOT NULL,
    actor_id uuid NOT NULL,
    organization_id uuid NOT NULL,
    membership_id uuid,
    category_id uuid,
    fee_id uuid,
    action varchar(40) NOT NULL,
    previous_status varchar(20),
    new_status varchar(20),
    previous_amount numeric(10,2),
    reason varchar(1000),
    CONSTRAINT fk_membership_event_actor FOREIGN KEY (actor_id) REFERENCES access.role_assignment(id),
    CONSTRAINT fk_membership_event_organization FOREIGN KEY (organization_id) REFERENCES organizations.organization(id),
    CONSTRAINT fk_membership_event_membership FOREIGN KEY (membership_id) REFERENCES membership.membership(id),
    CONSTRAINT fk_membership_event_category FOREIGN KEY (category_id) REFERENCES membership.membership_category(id),
    CONSTRAINT fk_membership_event_fee FOREIGN KEY (fee_id) REFERENCES membership.membership_fee(id),
    CONSTRAINT ck_membership_event_subject CHECK (num_nonnulls(membership_id, category_id) = 1)
);
CREATE INDEX ix_membership_event_membership ON membership.membership_event(membership_id, occurred_at);
CREATE INDEX ix_membership_event_category ON membership.membership_event(category_id, occurred_at);

CREATE FUNCTION membership.check_category() RETURNS trigger
LANGUAGE plpgsql SECURITY DEFINER SET search_path = pg_catalog AS $$
BEGIN
    IF TG_OP = 'INSERT' AND NOT EXISTS (SELECT 1 FROM organizations.organization o
            WHERE o.id = NEW.organization_id AND o.type = 'ASSOCIATION') THEN
        RAISE EXCEPTION 'Only an association has membership categories' USING ERRCODE = '23514';
    END IF;
    -- Retiring is final for the application account.
    IF TG_OP = 'UPDATE' AND session_user = 'ribolov_app' AND NEW.retired_at IS DISTINCT FROM OLD.retired_at
       AND (OLD.retired_at IS NOT NULL OR NEW.retired_at IS NULL) THEN
        RAISE EXCEPTION 'Invalid membership category change' USING ERRCODE = '42501';
    END IF;
    RETURN NEW;
END $$;
CREATE TRIGGER check_category BEFORE INSERT OR UPDATE ON membership.membership_category
FOR EACH ROW EXECUTE FUNCTION membership.check_category();

CREATE FUNCTION membership.check_fee() RETURNS trigger
LANGUAGE plpgsql SECURITY DEFINER SET search_path = pg_catalog AS $$
BEGIN
    IF TG_OP = 'INSERT' AND NOT EXISTS (SELECT 1 FROM membership.membership_category c
            JOIN access.role_assignment r ON r.organization_id = c.organization_id
            WHERE c.id = NEW.category_id AND c.retired_at IS NULL
              AND r.id = NEW.created_by_id AND r.role = 'ASSOCIATION_ADMIN') THEN
        RAISE EXCEPTION 'A price is set by the administrator of the association for a category in use' USING ERRCODE = '23514';
    END IF;
    -- The amount a membership was requested under never changes; only an unused price is corrected.
    IF TG_OP = 'UPDATE' AND NEW.amount IS DISTINCT FROM OLD.amount
       AND EXISTS (SELECT 1 FROM membership.membership m WHERE m.fee_id = OLD.id) THEN
        RAISE EXCEPTION 'A price in use cannot be corrected' USING ERRCODE = '23514';
    END IF;
    RETURN NEW;
END $$;
CREATE TRIGGER check_fee BEFORE INSERT OR UPDATE ON membership.membership_fee
FOR EACH ROW EXECUTE FUNCTION membership.check_fee();

CREATE FUNCTION membership.check_membership() RETURNS trigger
LANGUAGE plpgsql SECURITY DEFINER SET search_path = pg_catalog AS $$
BEGIN
    IF TG_OP = 'INSERT' THEN
        -- Waits for a correction of the price that is in progress, and blocks one until this request is written.
        PERFORM 1 FROM membership.membership_fee f WHERE f.id = NEW.fee_id FOR SHARE;
        -- The category, the price list version and the author belong to the same association, the
        -- association keeps the person, and the price is the one that applies on the first day.
        IF NOT EXISTS (SELECT 1 FROM membership.membership_category c
                JOIN membership.membership_fee f ON f.category_id = c.id
                JOIN access.role_assignment r ON r.organization_id = c.organization_id
                JOIN people.person_registration g ON g.organization_id = c.organization_id
                WHERE c.id = NEW.category_id AND c.organization_id = NEW.organization_id AND f.id = NEW.fee_id
                  AND r.id = NEW.requested_by_id AND r.role IN ('ASSOCIATION_ADMIN', 'OPERATOR')
                  AND g.person_id = NEW.person_id AND f.valid_from <= NEW.start_date
                  AND NOT EXISTS (SELECT 1 FROM membership.membership_fee n WHERE n.category_id = c.id
                        AND n.valid_from > f.valid_from AND n.valid_from <= NEW.start_date)) THEN
            RAISE EXCEPTION 'Membership does not match its association, person or price list' USING ERRCODE = '23514';
        END IF;
        IF session_user = 'ribolov_app' AND NEW.status <> 'REQUESTED' THEN
            RAISE EXCEPTION 'A membership starts as a request' USING ERRCODE = '42501';
        END IF;
    ELSIF session_user = 'ribolov_app' AND NEW.status IS DISTINCT FROM OLD.status THEN
        -- Staff decide on a request; only the administrator changes an approved membership.
        IF NOT ((OLD.status = 'REQUESTED' AND NEW.status IN ('APPROVED', 'REJECTED', 'CANCELLED'))
                OR (OLD.status = 'APPROVED' AND NEW.status IN ('SUSPENDED', 'TERMINATED'))
                OR (OLD.status = 'SUSPENDED' AND NEW.status IN ('APPROVED', 'TERMINATED')))
           OR (OLD.status <> 'REQUESTED' AND NOT EXISTS (SELECT 1 FROM access.operational_context() c
                WHERE c.role = 'ASSOCIATION_ADMIN' AND c.organization_id = OLD.organization_id)) THEN
            RAISE EXCEPTION 'Invalid membership status change' USING ERRCODE = '42501';
        END IF;
    END IF;
    RETURN NEW;
END $$;
CREATE TRIGGER check_membership BEFORE INSERT OR UPDATE ON membership.membership
FOR EACH ROW EXECUTE FUNCTION membership.check_membership();

-- An event stays within the association of the record it describes.
CREATE FUNCTION membership.check_event() RETURNS trigger
LANGUAGE plpgsql SECURITY DEFINER SET search_path = pg_catalog AS $$
BEGIN
    IF (NEW.membership_id IS NOT NULL AND NOT EXISTS (SELECT 1 FROM membership.membership m
            WHERE m.id = NEW.membership_id AND m.organization_id = NEW.organization_id))
       OR (NEW.category_id IS NOT NULL AND NOT EXISTS (SELECT 1 FROM membership.membership_category c
            WHERE c.id = NEW.category_id AND c.organization_id = NEW.organization_id))
       OR (NEW.fee_id IS NOT NULL AND NOT EXISTS (SELECT 1 FROM membership.membership_fee f
            WHERE f.id = NEW.fee_id AND f.category_id = NEW.category_id)) THEN
        RAISE EXCEPTION 'Membership event does not match its record' USING ERRCODE = '23514';
    END IF;
    RETURN NEW;
END $$;
CREATE TRIGGER check_event BEFORE INSERT ON membership.membership_event
FOR EACH ROW EXECUTE FUNCTION membership.check_event();

-- Whether the acting staff member's association owns the category; optionally only its administrator.
CREATE FUNCTION membership.operational_category(target uuid, administrator boolean) RETURNS boolean
LANGUAGE sql STABLE SECURITY DEFINER SET search_path = pg_catalog AS $$
    SELECT EXISTS (SELECT 1 FROM access.operational_context() c
        JOIN membership.membership_category g ON g.organization_id = c.organization_id
        WHERE g.id = target AND (NOT administrator OR c.role = 'ASSOCIATION_ADMIN'))
$$;
REVOKE ALL ON FUNCTION membership.operational_category(uuid, boolean) FROM PUBLIC;
GRANT EXECUTE ON FUNCTION membership.operational_category(uuid, boolean) TO ribolov_app;

ALTER TABLE membership.membership_category ENABLE ROW LEVEL SECURITY;
ALTER TABLE membership.membership_fee ENABLE ROW LEVEL SECURITY;
ALTER TABLE membership.membership ENABLE ROW LEVEL SECURITY;
ALTER TABLE membership.membership_event ENABLE ROW LEVEL SECURITY;

-- Nothing is deleted. Only the retirement, the amount of an unused price and the status change.
REVOKE UPDATE, DELETE ON membership.membership_category, membership.membership_fee, membership.membership,
    membership.membership_event FROM ribolov_app;
GRANT UPDATE(retired_at, version) ON membership.membership_category TO ribolov_app;
GRANT UPDATE(amount, version) ON membership.membership_fee TO ribolov_app;
GRANT UPDATE(status, version) ON membership.membership TO ribolov_app;

-- Staff read the categories and prices of their association; only its administrator changes them.
CREATE POLICY category_read ON membership.membership_category FOR SELECT TO ribolov_app
USING (EXISTS (SELECT 1 FROM access.operational_context() c WHERE c.organization_id = membership_category.organization_id));
CREATE POLICY category_insert ON membership.membership_category FOR INSERT TO ribolov_app
WITH CHECK (retired_at IS NULL AND EXISTS (SELECT 1 FROM access.operational_context() c
    WHERE c.role = 'ASSOCIATION_ADMIN' AND c.organization_id = membership_category.organization_id));
CREATE POLICY category_update ON membership.membership_category FOR UPDATE TO ribolov_app
USING (EXISTS (SELECT 1 FROM access.operational_context() c
    WHERE c.role = 'ASSOCIATION_ADMIN' AND c.organization_id = membership_category.organization_id))
WITH CHECK (EXISTS (SELECT 1 FROM access.operational_context() c
    WHERE c.role = 'ASSOCIATION_ADMIN' AND c.organization_id = membership_category.organization_id));

CREATE POLICY fee_read ON membership.membership_fee FOR SELECT TO ribolov_app
USING (membership.operational_category(category_id, false));
CREATE POLICY fee_insert ON membership.membership_fee FOR INSERT TO ribolov_app
WITH CHECK (membership.operational_category(category_id, true)
    AND EXISTS (SELECT 1 FROM access.operational_context() c WHERE c.assignment_id = membership_fee.created_by_id));
CREATE POLICY fee_update ON membership.membership_fee FOR UPDATE TO ribolov_app
USING (membership.operational_category(category_id, true)) WITH CHECK (membership.operational_category(category_id, true));

-- A request is written for a person the association keeps, in the name of the acting staff member.
CREATE POLICY membership_read ON membership.membership FOR SELECT TO ribolov_app
USING (EXISTS (SELECT 1 FROM access.operational_context() c WHERE c.organization_id = membership.organization_id));
CREATE POLICY membership_insert ON membership.membership FOR INSERT TO ribolov_app
WITH CHECK (people.operational_person(person_id) AND EXISTS (SELECT 1 FROM access.operational_context() c
    WHERE c.organization_id = membership.organization_id AND c.assignment_id = membership.requested_by_id));
CREATE POLICY membership_update ON membership.membership FOR UPDATE TO ribolov_app
USING (EXISTS (SELECT 1 FROM access.operational_context() c WHERE c.organization_id = membership.organization_id))
WITH CHECK (EXISTS (SELECT 1 FROM access.operational_context() c WHERE c.organization_id = membership.organization_id));

-- The history of a membership is part of its record, so both the administrator and operators read it.
CREATE POLICY membership_event_read ON membership.membership_event FOR SELECT TO ribolov_app
USING (EXISTS (SELECT 1 FROM access.operational_context() c WHERE c.organization_id = membership_event.organization_id));
CREATE POLICY membership_event_insert ON membership.membership_event FOR INSERT TO ribolov_app
WITH CHECK (EXISTS (SELECT 1 FROM access.operational_context() c
    WHERE c.organization_id = membership_event.organization_id AND c.assignment_id = membership_event.actor_id));
