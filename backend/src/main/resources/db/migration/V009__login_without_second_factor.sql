-- Login no longer uses a second factor (OTP). Row policies stop requiring the authentication level;
-- changes that need a fresh login keep the five-minute check of the password login time.

CREATE OR REPLACE FUNCTION access.admin_context()
RETURNS TABLE(user_id uuid, role varchar, organization_id uuid)
LANGUAGE sql STABLE SECURITY DEFINER SET search_path = pg_catalog AS $$
    SELECT u.id, r.role, r.organization_id
    FROM access.application_user u JOIN access.role_assignment r ON r.user_id = u.id
    LEFT JOIN organizations.organization o ON o.id = r.organization_id
    WHERE u.issuer = current_setting('ribolov.issuer', true)
      AND u.subject = current_setting('ribolov.subject', true) AND u.active
      AND r.id = nullif(current_setting('ribolov.assignment_id', true), '')::uuid
      AND r.role IN ('SYSTEM_ADMIN', 'ASSOCIATION_ADMIN')
      AND r.valid_from <= CURRENT_TIMESTAMP
      AND (r.valid_until IS NULL OR CURRENT_TIMESTAMP < r.valid_until)
      AND (r.revoked_at IS NULL OR CURRENT_TIMESTAMP < r.revoked_at)
      AND (r.organization_id IS NULL OR o.status = 'ACTIVE')
$$;

CREATE OR REPLACE FUNCTION access.operational_context()
RETURNS TABLE(user_id uuid, assignment_id uuid, role varchar, organization_id uuid)
LANGUAGE sql STABLE SECURITY DEFINER SET search_path = pg_catalog AS $$
    SELECT u.id, r.id, r.role, r.organization_id
    FROM access.application_user u JOIN access.role_assignment r ON r.user_id = u.id
    JOIN organizations.organization o ON o.id = r.organization_id
    WHERE u.issuer = current_setting('ribolov.issuer', true)
      AND u.subject = current_setting('ribolov.subject', true) AND u.active
      AND r.id = nullif(current_setting('ribolov.operation_assignment_id', true), '')::uuid
      AND r.role IN ('ASSOCIATION_ADMIN', 'OPERATOR')
      AND r.valid_from <= CURRENT_TIMESTAMP
      AND (r.valid_until IS NULL OR CURRENT_TIMESTAMP < r.valid_until)
      AND (r.revoked_at IS NULL OR CURRENT_TIMESTAMP < r.revoked_at)
      AND o.status = 'ACTIVE' AND o.type = 'ASSOCIATION'
$$;

-- Accepting a role still needs a login made within the last five minutes.
CREATE OR REPLACE FUNCTION access.invitation_recipient(target uuid, pending boolean DEFAULT false) RETURNS boolean
LANGUAGE sql STABLE SECURITY DEFINER SET search_path=pg_catalog AS $$
    SELECT EXISTS(SELECT 1 FROM access.role_invitation i WHERE i.id=target
        AND i.token_hash=nullif(current_setting('ribolov.invitation_hash',true),'')
        AND i.email=nullif(current_setting('ribolov.verified_email',true),'')
        AND nullif(current_setting('ribolov.issuer',true),'') IS NOT NULL
        AND nullif(current_setting('ribolov.subject',true),'') IS NOT NULL
        AND access.admin_is_fresh()
        AND (NOT pending OR (i.accepted_at IS NULL AND i.revoked_at IS NULL AND CURRENT_TIMESTAMP < i.expires_at)))
$$;

-- The recipient proves possession of the link and the invited, verified address. Connecting the
-- account additionally needs the code sent to that address, checked by the functions below.
CREATE OR REPLACE FUNCTION people.account_invitation_recipient(target uuid, pending boolean DEFAULT false) RETURNS boolean
LANGUAGE sql STABLE SECURITY DEFINER SET search_path = pg_catalog AS $$
    SELECT EXISTS (SELECT 1 FROM people.account_invitation i WHERE i.id = target
        AND i.token_hash = nullif(current_setting('ribolov.account_invitation_hash', true), '')
        AND i.email = nullif(current_setting('ribolov.verified_email', true), '')
        AND nullif(current_setting('ribolov.issuer', true), '') IS NOT NULL
        AND nullif(current_setting('ribolov.subject', true), '') IS NOT NULL
        AND (NOT pending OR (i.accepted_at IS NULL AND i.revoked_at IS NULL AND CURRENT_TIMESTAMP < i.expires_at)))
$$;

CREATE TABLE people.account_link_code (
    id uuid PRIMARY KEY,
    version bigint NOT NULL DEFAULT 0,
    invitation_id uuid NOT NULL,
    -- The OIDC identity that asked for the code.
    issuer varchar(500) NOT NULL CHECK (length(btrim(issuer)) > 0),
    subject varchar(255) NOT NULL CHECK (length(btrim(subject)) > 0),
    -- Only the digest of the code is stored.
    code_hash varchar(64) NOT NULL,
    created_at timestamptz NOT NULL,
    expires_at timestamptz NOT NULL CHECK (expires_at = created_at + interval '10 minutes'),
    attempts integer NOT NULL DEFAULT 0 CHECK (attempts BETWEEN 0 AND 5),
    used_at timestamptz,
    CONSTRAINT fk_account_link_code_invitation FOREIGN KEY (invitation_id) REFERENCES people.account_invitation(id),
    CONSTRAINT ck_account_link_code_used CHECK (used_at IS NULL OR (used_at >= created_at AND used_at < expires_at))
);
CREATE INDEX ix_account_link_code_latest ON people.account_link_code(invitation_id, issuer, subject, created_at DESC);

CREATE FUNCTION people.own_link_code(target_issuer varchar, target_subject varchar) RETURNS boolean
LANGUAGE sql STABLE SET search_path = pg_catalog AS $$
    SELECT target_issuer = nullif(current_setting('ribolov.issuer', true), '')
       AND target_subject = nullif(current_setting('ribolov.subject', true), '')
$$;

-- A new code for an open invitation, at most one a minute for the same identity.
CREATE FUNCTION people.account_link_code_allowed(target_invitation uuid, target_issuer varchar, target_subject varchar,
    target_created timestamptz) RETURNS boolean
LANGUAGE sql STABLE SECURITY DEFINER SET search_path = pg_catalog AS $$
    SELECT people.own_link_code(target_issuer, target_subject)
       AND people.account_invitation_recipient(target_invitation, true) AND people.account_invitation_author_valid(target_invitation)
       AND target_created BETWEEN CURRENT_TIMESTAMP - interval '30 seconds' AND clock_timestamp() + interval '30 seconds'
       AND NOT EXISTS (SELECT 1 FROM people.account_link_code c WHERE c.invitation_id = target_invitation
            AND c.issuer = target_issuer AND c.subject = target_subject AND c.created_at > target_created - interval '60 seconds')
$$;

-- The code of this identity was confirmed in the current transaction with the digest of the entered code.
CREATE FUNCTION people.account_link_code_confirmed(target_invitation uuid) RETURNS boolean
LANGUAGE sql STABLE SECURITY DEFINER SET search_path = pg_catalog AS $$
    SELECT EXISTS (SELECT 1 FROM people.account_link_code c WHERE c.invitation_id = target_invitation
        AND people.own_link_code(c.issuer, c.subject) AND c.used_at IS NOT NULL AND CURRENT_TIMESTAMP < c.expires_at
        AND c.code_hash = nullif(current_setting('ribolov.account_link_code_hash', true), ''))
$$;

CREATE OR REPLACE FUNCTION people.pending_account_link() RETURNS boolean
LANGUAGE sql STABLE SECURITY DEFINER SET search_path = pg_catalog AS $$
    SELECT EXISTS (SELECT 1 FROM people.account_invitation i
        WHERE people.account_invitation_recipient(i.id, true) AND people.account_invitation_author_valid(i.id)
          AND people.account_link_code_confirmed(i.id))
$$;

CREATE OR REPLACE FUNCTION people.account_link_allowed(target_person uuid, target_user uuid) RETURNS boolean
LANGUAGE sql STABLE SECURITY DEFINER SET search_path = pg_catalog AS $$
    SELECT people.own_account_user(target_user) AND EXISTS (SELECT 1 FROM people.account_invitation i
        WHERE i.person_id = target_person AND people.account_invitation_recipient(i.id, true)
          AND people.account_invitation_author_valid(i.id) AND people.account_link_code_confirmed(i.id))
$$;

REVOKE ALL ON FUNCTION people.own_link_code(varchar, varchar),
    people.account_link_code_allowed(uuid, varchar, varchar, timestamptz), people.account_link_code_confirmed(uuid) FROM PUBLIC;
GRANT EXECUTE ON FUNCTION people.own_link_code(varchar, varchar),
    people.account_link_code_allowed(uuid, varchar, varchar, timestamptz), people.account_link_code_confirmed(uuid) TO ribolov_app;

ALTER TABLE people.account_link_code ENABLE ROW LEVEL SECURITY;
REVOKE UPDATE, DELETE ON people.account_link_code FROM ribolov_app;
GRANT UPDATE(version, attempts, used_at) ON people.account_link_code TO ribolov_app;

-- Only the identity that asked for a code sees and uses it, and only while it holds the link.
CREATE POLICY account_link_code_read ON people.account_link_code FOR SELECT TO ribolov_app
USING (people.own_link_code(issuer, subject) AND people.account_invitation_recipient(invitation_id, false));
CREATE POLICY account_link_code_insert ON people.account_link_code FOR INSERT TO ribolov_app
WITH CHECK (attempts = 0 AND used_at IS NULL AND people.account_link_code_allowed(invitation_id, issuer, subject, created_at));
CREATE POLICY account_link_code_update ON people.account_link_code FOR UPDATE TO ribolov_app
USING (people.own_link_code(issuer, subject) AND people.account_invitation_recipient(invitation_id, true))
WITH CHECK (people.own_link_code(issuer, subject) AND people.account_invitation_recipient(invitation_id, true));

-- An open code either counts one wrong attempt or is used once, with the digest of the entered code.
CREATE FUNCTION people.check_account_link_code() RETURNS trigger
LANGUAGE plpgsql SECURITY DEFINER SET search_path = pg_catalog AS $$
BEGIN
    IF session_user <> 'ribolov_app' THEN RETURN NEW; END IF;
    IF OLD.used_at IS NOT NULL OR OLD.attempts >= 5 OR CURRENT_TIMESTAMP >= OLD.expires_at THEN
        RAISE EXCEPTION 'Account link code is no longer open' USING ERRCODE = '42501';
    END IF;
    IF NEW.used_at IS NOT NULL THEN
        IF NEW.attempts <> OLD.attempts
           OR OLD.code_hash IS DISTINCT FROM nullif(current_setting('ribolov.account_link_code_hash', true), '') THEN
            RAISE EXCEPTION 'Invalid account link code' USING ERRCODE = '42501';
        END IF;
    ELSIF NEW.attempts <> OLD.attempts + 1 THEN
        RAISE EXCEPTION 'Invalid account link code attempt' USING ERRCODE = '42501';
    END IF;
    RETURN NEW;
END $$;
CREATE TRIGGER check_account_link_code BEFORE UPDATE ON people.account_link_code
FOR EACH ROW EXECUTE FUNCTION people.check_account_link_code();

-- Accepting an invitation now also requires the confirmed code.
CREATE OR REPLACE FUNCTION people.check_account_invitation_transition() RETURNS trigger
LANGUAGE plpgsql SECURITY DEFINER SET search_path = pg_catalog AS $$
BEGIN
    IF session_user <> 'ribolov_app' THEN RETURN NEW; END IF;
    IF NEW.accepted_account_id IS DISTINCT FROM OLD.accepted_account_id OR NEW.accepted_at IS DISTINCT FROM OLD.accepted_at THEN
        IF OLD.accepted_at IS NOT NULL OR OLD.revoked_at IS NOT NULL OR NEW.accepted_at IS NULL
           OR NOT people.account_invitation_recipient(OLD.id, true) OR NOT people.account_invitation_author_valid(OLD.id)
           OR NOT people.account_link_code_confirmed(OLD.id)
           OR NOT EXISTS (SELECT 1 FROM people.person_account a WHERE a.id = NEW.accepted_account_id
                AND a.person_id = OLD.person_id AND a.ended_at IS NULL AND people.own_account_user(a.user_id)) THEN
            RAISE EXCEPTION 'Invalid account invitation acceptance' USING ERRCODE = '42501';
        END IF;
    END IF;
    IF NEW.revoked_at IS DISTINCT FROM OLD.revoked_at THEN
        IF OLD.revoked_at IS NOT NULL OR OLD.accepted_at IS NOT NULL OR NEW.revoked_at IS NULL
           OR NOT EXISTS (SELECT 1 FROM access.operational_context() c WHERE c.organization_id = OLD.organization_id) THEN
            RAISE EXCEPTION 'Invalid account invitation revocation' USING ERRCODE = '42501';
        END IF;
    END IF;
    IF (NEW.sent_at, NEW.attempts, NEW.next_attempt_at, NEW.delivery_failure)
           IS DISTINCT FROM (OLD.sent_at, OLD.attempts, OLD.next_attempt_at, OLD.delivery_failure) THEN
        IF current_setting('ribolov.account_invitation_worker', true) IS DISTINCT FROM 'true' THEN
            RAISE EXCEPTION 'Invalid account invitation delivery change' USING ERRCODE = '42501';
        END IF;
    END IF;
    RETURN NEW;
END $$;
