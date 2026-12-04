-- People: one person per individual, kept by the associations that recorded them.
CREATE TABLE people.person (
    id uuid PRIMARY KEY,
    version bigint NOT NULL DEFAULT 0,
    first_name varchar(100) NOT NULL CHECK (length(btrim(first_name)) > 0),
    last_name varchar(100) NOT NULL CHECK (length(btrim(last_name)) > 0),
    -- Lower-case name without diacritics, used only to find people and duplicate candidates.
    normalized_name varchar(210) NOT NULL CHECK (length(normalized_name) > 0),
    birth_date date NOT NULL,
    -- ISO 3166-1 alpha-2 country of residence, not citizenship; NULL means unknown.
    residence_country varchar(2) CHECK (residence_country ~ '^[A-Z]{2}$'),
    email varchar(254) CHECK (email = lower(btrim(email))),
    phone varchar(50),
    identity_status varchar(20) NOT NULL CHECK (identity_status IN ('UNVERIFIED', 'VERIFIED'))
);
CREATE INDEX ix_person_match ON people.person(normalized_name, birth_date);

-- The association that recorded a person may work with that person's data.
CREATE TABLE people.person_registration (
    id uuid PRIMARY KEY,
    person_id uuid NOT NULL,
    organization_id uuid NOT NULL,
    registered_by_id uuid NOT NULL,
    registered_at timestamptz NOT NULL,
    CONSTRAINT fk_registration_person FOREIGN KEY (person_id) REFERENCES people.person(id),
    CONSTRAINT fk_registration_organization FOREIGN KEY (organization_id) REFERENCES organizations.organization(id),
    CONSTRAINT fk_registration_author FOREIGN KEY (registered_by_id) REFERENCES access.role_assignment(id),
    CONSTRAINT uq_registration UNIQUE (person_id, organization_id)
);
CREATE INDEX ix_registration_organization ON people.person_registration(organization_id);

CREATE TABLE people.identity_verification (
    id uuid PRIMARY KEY,
    person_id uuid NOT NULL,
    verified_by_id uuid NOT NULL,
    method varchar(30) NOT NULL CHECK (method IN ('ID_CARD', 'PASSPORT', 'DRIVING_LICENCE', 'OTHER')),
    verified_at timestamptz NOT NULL,
    note varchar(500),
    CONSTRAINT fk_verification_person FOREIGN KEY (person_id) REFERENCES people.person(id),
    CONSTRAINT fk_verification_author FOREIGN KEY (verified_by_id) REFERENCES access.role_assignment(id),
    -- A NULL note must fail explicitly; a CHECK that evaluates to NULL would pass.
    CONSTRAINT ck_verification_note CHECK (method <> 'OTHER' OR (note IS NOT NULL AND length(btrim(note)) > 0))
);
CREATE INDEX ix_verification_person ON people.identity_verification(person_id, verified_at DESC);

CREATE TABLE people.person_event (
    id uuid PRIMARY KEY,
    occurred_at timestamptz NOT NULL,
    actor_id uuid NOT NULL,
    organization_id uuid NOT NULL,
    person_id uuid NOT NULL,
    verification_id uuid,
    action varchar(40) NOT NULL,
    reason varchar(1000),
    -- Identity data as it was before a change; filled only when that data changed.
    previous_first_name varchar(100),
    previous_last_name varchar(100),
    previous_birth_date date,
    CONSTRAINT fk_person_event_actor FOREIGN KEY (actor_id) REFERENCES access.role_assignment(id),
    CONSTRAINT fk_person_event_organization FOREIGN KEY (organization_id) REFERENCES organizations.organization(id),
    CONSTRAINT fk_person_event_person FOREIGN KEY (person_id) REFERENCES people.person(id),
    CONSTRAINT fk_person_event_verification FOREIGN KEY (verification_id) REFERENCES people.identity_verification(id)
);
CREATE INDEX ix_person_event_person ON people.person_event(person_id, occurred_at DESC);

-- Only an association can keep people, and only its own staff may be named as author.
CREATE FUNCTION people.check_registration() RETURNS trigger
LANGUAGE plpgsql SECURITY DEFINER SET search_path = pg_catalog AS $$
BEGIN
    IF NOT EXISTS (SELECT 1 FROM access.role_assignment r JOIN organizations.organization o ON o.id = r.organization_id
            WHERE r.id = NEW.registered_by_id AND r.organization_id = NEW.organization_id
              AND o.type = 'ASSOCIATION' AND r.role IN ('ASSOCIATION_ADMIN', 'OPERATOR')) THEN
        RAISE EXCEPTION 'A person is recorded by staff of the same association' USING ERRCODE = '23514';
    END IF;
    RETURN NEW;
END $$;
CREATE TRIGGER check_registration BEFORE INSERT ON people.person_registration
FOR EACH ROW EXECUTE FUNCTION people.check_registration();

-- The operational context of association staff. It is separate from the administrative context,
-- so everyday work with records never gains the row policies of organization and role management.
CREATE FUNCTION access.operational_context()
RETURNS TABLE(user_id uuid, assignment_id uuid, role varchar, organization_id uuid)
LANGUAGE sql STABLE SECURITY DEFINER SET search_path = pg_catalog AS $$
    SELECT u.id, r.id, r.role, r.organization_id
    FROM access.application_user u JOIN access.role_assignment r ON r.user_id = u.id
    JOIN organizations.organization o ON o.id = r.organization_id
    WHERE u.issuer = current_setting('ribolov.issuer', true)
      AND u.subject = current_setting('ribolov.subject', true) AND u.active
      AND r.id = nullif(current_setting('ribolov.operation_assignment_id', true), '')::uuid
      AND current_setting('ribolov.acr', true) = '2'
      AND r.role IN ('ASSOCIATION_ADMIN', 'OPERATOR')
      AND r.valid_from <= CURRENT_TIMESTAMP
      AND (r.valid_until IS NULL OR CURRENT_TIMESTAMP < r.valid_until)
      AND (r.revoked_at IS NULL OR CURRENT_TIMESTAMP < r.revoked_at)
      AND o.status = 'ACTIVE' AND o.type = 'ASSOCIATION'
$$;

-- Staff see who among their own association's staff made a record, not accounts elsewhere.
CREATE FUNCTION access.operational_can_read_user(target uuid) RETURNS boolean
LANGUAGE sql STABLE SECURITY DEFINER SET search_path = pg_catalog AS $$
    SELECT EXISTS (SELECT 1 FROM access.operational_context() c
        JOIN access.role_assignment r ON r.organization_id = c.organization_id WHERE r.user_id = target)
$$;

CREATE FUNCTION people.operational_person(target uuid) RETURNS boolean
LANGUAGE sql STABLE SECURITY DEFINER SET search_path = pg_catalog AS $$
    SELECT EXISTS (SELECT 1 FROM access.operational_context() c
        JOIN people.person_registration g ON g.organization_id = c.organization_id WHERE g.person_id = target)
$$;

-- A registration written by staff only introduces a new person. Attaching a person that another
-- association already keeps needs its own controlled procedure, so knowing an identifier is not enough.
CREATE FUNCTION people.person_is_unregistered(target uuid) RETURNS boolean
LANGUAGE sql STABLE SECURITY DEFINER SET search_path = pg_catalog AS $$
    SELECT NOT EXISTS (SELECT 1 FROM people.person_registration g WHERE g.person_id = target)
$$;

REVOKE ALL ON FUNCTION access.operational_context(), access.operational_can_read_user(uuid),
    people.operational_person(uuid), people.person_is_unregistered(uuid) FROM PUBLIC;
GRANT EXECUTE ON FUNCTION access.operational_context(), access.operational_can_read_user(uuid),
    people.operational_person(uuid), people.person_is_unregistered(uuid) TO ribolov_app;

CREATE POLICY operational_role_read ON access.role_assignment FOR SELECT TO ribolov_app
USING (EXISTS (SELECT 1 FROM access.operational_context() c WHERE c.organization_id = role_assignment.organization_id));
CREATE POLICY operational_user_read ON access.application_user FOR SELECT TO ribolov_app
USING (access.operational_can_read_user(id));

ALTER TABLE people.person ENABLE ROW LEVEL SECURITY;
ALTER TABLE people.person_registration ENABLE ROW LEVEL SECURITY;
ALTER TABLE people.identity_verification ENABLE ROW LEVEL SECURITY;
ALTER TABLE people.person_event ENABLE ROW LEVEL SECURITY;

-- Nothing is deleted; history rows are never changed.
REVOKE UPDATE, DELETE ON people.person, people.person_registration, people.identity_verification, people.person_event FROM ribolov_app;
GRANT UPDATE(first_name, last_name, normalized_name, birth_date, residence_country, email, phone, identity_status, version)
    ON people.person TO ribolov_app;

CREATE POLICY person_read ON people.person FOR SELECT TO ribolov_app
USING (people.operational_person(id));
-- The registration that makes a new person visible is written in the same transaction.
CREATE POLICY person_insert ON people.person FOR INSERT TO ribolov_app
WITH CHECK (EXISTS (SELECT 1 FROM access.operational_context()));
CREATE POLICY person_update ON people.person FOR UPDATE TO ribolov_app
USING (people.operational_person(id)) WITH CHECK (people.operational_person(id));

CREATE POLICY registration_read ON people.person_registration FOR SELECT TO ribolov_app
USING (EXISTS (SELECT 1 FROM access.operational_context() c WHERE c.organization_id = person_registration.organization_id));
CREATE POLICY registration_insert ON people.person_registration FOR INSERT TO ribolov_app
WITH CHECK (people.person_is_unregistered(person_id) AND EXISTS (SELECT 1 FROM access.operational_context() c
    WHERE c.organization_id = person_registration.organization_id AND c.assignment_id = person_registration.registered_by_id));

CREATE POLICY verification_read ON people.identity_verification FOR SELECT TO ribolov_app
USING (people.operational_person(person_id));
CREATE POLICY verification_insert ON people.identity_verification FOR INSERT TO ribolov_app
WITH CHECK (people.operational_person(person_id)
    AND EXISTS (SELECT 1 FROM access.operational_context() c WHERE c.assignment_id = identity_verification.verified_by_id));

-- The business audit of an association is read by its administrator only.
CREATE POLICY person_event_read ON people.person_event FOR SELECT TO ribolov_app
USING (EXISTS (SELECT 1 FROM access.operational_context() c
    WHERE c.role = 'ASSOCIATION_ADMIN' AND c.organization_id = person_event.organization_id));
CREATE POLICY person_event_insert ON people.person_event FOR INSERT TO ribolov_app
WITH CHECK (people.operational_person(person_id) AND EXISTS (SELECT 1 FROM access.operational_context() c
    WHERE c.organization_id = person_event.organization_id AND c.assignment_id = person_event.actor_id));
