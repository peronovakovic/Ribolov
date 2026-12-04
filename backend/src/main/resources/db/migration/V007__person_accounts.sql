-- Connecting a person to their own portal account through a one-time invitation from association staff.
CREATE TABLE people.person_account (
    id uuid PRIMARY KEY,
    version bigint NOT NULL DEFAULT 0,
    person_id uuid NOT NULL,
    user_id uuid NOT NULL,
    linked_at timestamptz NOT NULL,
    ended_at timestamptz,
    CONSTRAINT fk_person_account_person FOREIGN KEY (person_id) REFERENCES people.person(id),
    CONSTRAINT fk_person_account_user FOREIGN KEY (user_id) REFERENCES access.application_user(id),
    CONSTRAINT ck_person_account_period CHECK (ended_at IS NULL OR ended_at > linked_at)
);
-- A person has at most one current account, and an account belongs to at most one person.
CREATE UNIQUE INDEX uq_person_account_person ON people.person_account(person_id) WHERE ended_at IS NULL;
CREATE UNIQUE INDEX uq_person_account_user ON people.person_account(user_id) WHERE ended_at IS NULL;

CREATE TABLE people.account_invitation (
    id uuid PRIMARY KEY,
    version bigint NOT NULL DEFAULT 0,
    person_id uuid NOT NULL,
    organization_id uuid NOT NULL,
    invited_by_id uuid NOT NULL,
    accepted_account_id uuid UNIQUE,
    email varchar(254) NOT NULL CHECK (length(email) > 0 AND email = lower(btrim(email))),
    -- Only the digest of the link is stored.
    token_hash varchar(64) NOT NULL UNIQUE,
    created_at timestamptz NOT NULL,
    expires_at timestamptz NOT NULL CHECK (expires_at = created_at + interval '48 hours'),
    accepted_at timestamptz,
    revoked_at timestamptz,
    sent_at timestamptz,
    attempts integer NOT NULL DEFAULT 0 CHECK (attempts >= 0),
    next_attempt_at timestamptz NOT NULL,
    delivery_failure varchar(30),
    CONSTRAINT fk_account_invitation_person FOREIGN KEY (person_id) REFERENCES people.person(id),
    CONSTRAINT fk_account_invitation_organization FOREIGN KEY (organization_id) REFERENCES organizations.organization(id),
    CONSTRAINT fk_account_invitation_author FOREIGN KEY (invited_by_id) REFERENCES access.role_assignment(id),
    CONSTRAINT fk_account_invitation_account FOREIGN KEY (accepted_account_id) REFERENCES people.person_account(id),
    CONSTRAINT ck_account_invitation_accepted CHECK ((accepted_account_id IS NULL) = (accepted_at IS NULL)),
    CONSTRAINT ck_account_invitation_state CHECK (accepted_at IS NULL OR revoked_at IS NULL)
);
-- One open invitation per person; an expired one is closed before the next is issued.
CREATE UNIQUE INDEX uq_account_invitation_open ON people.account_invitation(person_id)
    WHERE accepted_at IS NULL AND revoked_at IS NULL;
CREATE INDEX ix_account_invitation_organization ON people.account_invitation(organization_id, created_at DESC);
CREATE INDEX ix_account_invitation_delivery ON people.account_invitation(next_attempt_at)
    WHERE sent_at IS NULL AND revoked_at IS NULL AND accepted_at IS NULL;

ALTER TABLE people.person_event
    ADD COLUMN account_invitation_id uuid,
    ADD COLUMN person_account_id uuid,
    ADD CONSTRAINT fk_person_event_invitation FOREIGN KEY (account_invitation_id) REFERENCES people.account_invitation(id),
    ADD CONSTRAINT fk_person_event_account FOREIGN KEY (person_account_id) REFERENCES people.person_account(id);

-- The signed-in identity owns this local account, active or not.
CREATE FUNCTION people.own_account_user(target uuid) RETURNS boolean
LANGUAGE sql STABLE SECURITY DEFINER SET search_path = pg_catalog AS $$
    SELECT EXISTS (SELECT 1 FROM access.application_user u WHERE u.id = target
        AND u.issuer = current_setting('ribolov.issuer', true) AND u.subject = current_setting('ribolov.subject', true))
$$;

-- The recipient proves possession of the link, the invited address and a fresh login with the second factor.
CREATE FUNCTION people.account_invitation_recipient(target uuid, pending boolean DEFAULT false) RETURNS boolean
LANGUAGE sql STABLE SECURITY DEFINER SET search_path = pg_catalog AS $$
    SELECT EXISTS (SELECT 1 FROM people.account_invitation i WHERE i.id = target
        AND i.token_hash = nullif(current_setting('ribolov.account_invitation_hash', true), '')
        AND i.email = nullif(current_setting('ribolov.verified_email', true), '')
        AND nullif(current_setting('ribolov.issuer', true), '') IS NOT NULL
        AND nullif(current_setting('ribolov.subject', true), '') IS NOT NULL
        AND current_setting('ribolov.acr', true) = '2' AND access.admin_is_fresh()
        AND (NOT pending OR (i.accepted_at IS NULL AND i.revoked_at IS NULL AND CURRENT_TIMESTAMP < i.expires_at)))
$$;

-- Related rows are visible to the recipient and, for the one invitation being sent, to the delivery worker.
CREATE FUNCTION people.account_invitation_visible(target uuid) RETURNS boolean
LANGUAGE sql STABLE SECURITY DEFINER SET search_path = pg_catalog AS $$
    SELECT people.account_invitation_recipient(target, false)
        OR (current_setting('ribolov.account_invitation_worker', true) = 'true'
            AND target = nullif(current_setting('ribolov.delivery_account_invitation_id', true), '')::uuid)
$$;

-- The author must still be staff of the inviting association and the person's identity still confirmed.
CREATE FUNCTION people.account_invitation_author_valid(target uuid) RETURNS boolean
LANGUAGE sql STABLE SECURITY DEFINER SET search_path = pg_catalog AS $$
    SELECT EXISTS (SELECT 1 FROM people.account_invitation i
        JOIN access.role_assignment r ON r.id = i.invited_by_id JOIN access.application_user u ON u.id = r.user_id
        JOIN organizations.organization o ON o.id = i.organization_id JOIN people.person p ON p.id = i.person_id
        WHERE i.id = target AND u.active AND o.status = 'ACTIVE' AND r.organization_id = i.organization_id
          AND r.role IN ('ASSOCIATION_ADMIN', 'OPERATOR') AND p.identity_status = 'VERIFIED'
          AND r.valid_from <= CURRENT_TIMESTAMP AND (r.valid_until IS NULL OR CURRENT_TIMESTAMP < r.valid_until)
          AND (r.revoked_at IS NULL OR CURRENT_TIMESTAMP < r.revoked_at))
$$;

CREATE FUNCTION people.pending_account_link() RETURNS boolean
LANGUAGE sql STABLE SECURITY DEFINER SET search_path = pg_catalog AS $$
    SELECT EXISTS (SELECT 1 FROM people.account_invitation i
        WHERE people.account_invitation_recipient(i.id, true) AND people.account_invitation_author_valid(i.id))
$$;

CREATE FUNCTION people.account_link_allowed(target_person uuid, target_user uuid) RETURNS boolean
LANGUAGE sql STABLE SECURITY DEFINER SET search_path = pg_catalog AS $$
    SELECT people.own_account_user(target_user) AND EXISTS (SELECT 1 FROM people.account_invitation i
        WHERE i.person_id = target_person AND people.account_invitation_recipient(i.id, true)
          AND people.account_invitation_author_valid(i.id))
$$;

CREATE FUNCTION people.account_invitation_person_visible(target uuid) RETURNS boolean
LANGUAGE sql STABLE SECURITY DEFINER SET search_path = pg_catalog AS $$
    SELECT EXISTS (SELECT 1 FROM people.account_invitation i WHERE i.person_id = target AND people.account_invitation_visible(i.id))
$$;
CREATE FUNCTION people.account_invitation_org_visible(target uuid) RETURNS boolean
LANGUAGE sql STABLE SECURITY DEFINER SET search_path = pg_catalog AS $$
    SELECT EXISTS (SELECT 1 FROM people.account_invitation i WHERE i.organization_id = target AND people.account_invitation_visible(i.id))
$$;
CREATE FUNCTION people.account_invitation_role_visible(target uuid) RETURNS boolean
LANGUAGE sql STABLE SECURITY DEFINER SET search_path = pg_catalog AS $$
    SELECT EXISTS (SELECT 1 FROM people.account_invitation i WHERE i.invited_by_id = target AND people.account_invitation_visible(i.id))
$$;
-- The author's account, and the recipient's own account even when it was deactivated, so it is never recreated.
CREATE FUNCTION people.account_invitation_user_visible(target uuid) RETURNS boolean
LANGUAGE sql STABLE SECURITY DEFINER SET search_path = pg_catalog AS $$
    SELECT EXISTS (SELECT 1 FROM people.account_invitation i JOIN access.role_assignment r ON r.id = i.invited_by_id
            WHERE r.user_id = target AND people.account_invitation_visible(i.id))
        OR (people.own_account_user(target)
            AND EXISTS (SELECT 1 FROM people.account_invitation i WHERE people.account_invitation_recipient(i.id, false)))
$$;

-- The audit of an acceptance may only describe the link that was just made by the recipient's own angler role.
CREATE FUNCTION people.account_link_event_allowed(target_invitation uuid, target_account uuid, target_actor uuid,
    target_organization uuid, target_person uuid) RETURNS boolean
LANGUAGE sql STABLE SECURITY DEFINER SET search_path = pg_catalog AS $$
    SELECT EXISTS (SELECT 1 FROM people.account_invitation i
        JOIN people.person_account a ON a.id = i.accepted_account_id
        JOIN access.role_assignment r ON r.id = target_actor
        WHERE i.id = target_invitation AND a.id = target_account AND i.organization_id = target_organization
          AND i.person_id = target_person AND a.person_id = target_person
          AND r.role = 'ANGLER' AND r.user_id = a.user_id AND people.own_account_user(a.user_id)
          AND people.account_invitation_recipient(i.id, false))
$$;

REVOKE ALL ON FUNCTION people.own_account_user(uuid), people.account_invitation_recipient(uuid, boolean),
    people.account_invitation_visible(uuid), people.account_invitation_author_valid(uuid), people.pending_account_link(),
    people.account_link_allowed(uuid, uuid), people.account_invitation_person_visible(uuid),
    people.account_invitation_org_visible(uuid), people.account_invitation_role_visible(uuid),
    people.account_invitation_user_visible(uuid), people.account_link_event_allowed(uuid, uuid, uuid, uuid, uuid) FROM PUBLIC;
GRANT EXECUTE ON FUNCTION people.own_account_user(uuid), people.account_invitation_recipient(uuid, boolean),
    people.account_invitation_visible(uuid), people.account_invitation_author_valid(uuid), people.pending_account_link(),
    people.account_link_allowed(uuid, uuid), people.account_invitation_person_visible(uuid),
    people.account_invitation_org_visible(uuid), people.account_invitation_role_visible(uuid),
    people.account_invitation_user_visible(uuid), people.account_link_event_allowed(uuid, uuid, uuid, uuid, uuid) TO ribolov_app;

ALTER TABLE people.person_account ENABLE ROW LEVEL SECURITY;
ALTER TABLE people.account_invitation ENABLE ROW LEVEL SECURITY;
REVOKE UPDATE, DELETE ON people.person_account, people.account_invitation FROM ribolov_app;
GRANT UPDATE(ended_at, version) ON people.person_account TO ribolov_app;
GRANT UPDATE(version, accepted_account_id, accepted_at, revoked_at, sent_at, attempts, next_attempt_at, delivery_failure)
    ON people.account_invitation TO ribolov_app;

CREATE POLICY account_invitation_read ON people.account_invitation FOR SELECT TO ribolov_app
USING (EXISTS (SELECT 1 FROM access.operational_context() c WHERE c.organization_id = account_invitation.organization_id)
    OR people.account_invitation_recipient(id, false)
    OR current_setting('ribolov.account_invitation_worker', true) = 'true');
CREATE POLICY account_invitation_insert ON people.account_invitation FOR INSERT TO ribolov_app
WITH CHECK (accepted_at IS NULL AND revoked_at IS NULL AND people.operational_person(person_id)
    AND EXISTS (SELECT 1 FROM access.operational_context() c
        WHERE c.organization_id = account_invitation.organization_id AND c.assignment_id = account_invitation.invited_by_id));
-- Which columns each party may change is decided by the transition trigger below.
CREATE POLICY account_invitation_update ON people.account_invitation FOR UPDATE TO ribolov_app
USING (EXISTS (SELECT 1 FROM access.operational_context() c WHERE c.organization_id = account_invitation.organization_id)
    OR people.account_invitation_recipient(id, false)
    OR current_setting('ribolov.account_invitation_worker', true) = 'true')
WITH CHECK (EXISTS (SELECT 1 FROM access.operational_context() c WHERE c.organization_id = account_invitation.organization_id)
    OR people.account_invitation_recipient(id, false)
    OR current_setting('ribolov.account_invitation_worker', true) = 'true');

CREATE POLICY person_account_read ON people.person_account FOR SELECT TO ribolov_app
USING (people.operational_person(person_id) OR people.own_account_user(user_id)
    OR people.account_invitation_person_visible(person_id));
CREATE POLICY person_account_insert ON people.person_account FOR INSERT TO ribolov_app
WITH CHECK (ended_at IS NULL AND people.account_link_allowed(person_id, user_id));
-- Only the administrator of the association that keeps the person may end a link.
CREATE POLICY person_account_update ON people.person_account FOR UPDATE TO ribolov_app
USING (people.operational_person(person_id)
    AND EXISTS (SELECT 1 FROM access.operational_context() c WHERE c.role = 'ASSOCIATION_ADMIN'))
WITH CHECK (people.operational_person(person_id)
    AND EXISTS (SELECT 1 FROM access.operational_context() c WHERE c.role = 'ASSOCIATION_ADMIN'));

CREATE POLICY account_invitation_person_read ON people.person FOR SELECT TO ribolov_app
USING (people.account_invitation_person_visible(id));
CREATE POLICY account_invitation_org_read ON organizations.organization FOR SELECT TO ribolov_app
USING (people.account_invitation_org_visible(id));
CREATE POLICY account_invitation_role_read ON access.role_assignment FOR SELECT TO ribolov_app
USING (people.account_invitation_role_visible(id));
CREATE POLICY account_invitation_user_read ON access.application_user FOR SELECT TO ribolov_app
USING (people.account_invitation_user_visible(id));

-- Accepting a valid invitation is the only way a person creates their own account and angler role.
CREATE POLICY account_link_user_insert ON access.application_user FOR INSERT TO ribolov_app
WITH CHECK (issuer = current_setting('ribolov.issuer', true) AND subject = current_setting('ribolov.subject', true)
    AND active AND people.pending_account_link());
CREATE POLICY account_link_role_insert ON access.role_assignment FOR INSERT TO ribolov_app
WITH CHECK (role = 'ANGLER' AND organization_id IS NULL AND revoked_at IS NULL AND valid_until IS NULL
    AND people.own_account_user(user_id) AND people.pending_account_link()
    AND valid_from BETWEEN CURRENT_TIMESTAMP AND clock_timestamp() + interval '30 seconds');

CREATE POLICY account_link_event_insert ON people.person_event FOR INSERT TO ribolov_app
WITH CHECK (action = 'ACCOUNT_LINKED'
    AND people.account_link_event_allowed(account_invitation_id, person_account_id, actor_id, organization_id, person_id));

CREATE FUNCTION people.check_account_invitation_transition() RETURNS trigger
LANGUAGE plpgsql SECURITY DEFINER SET search_path = pg_catalog AS $$
BEGIN
    IF session_user <> 'ribolov_app' THEN RETURN NEW; END IF;
    IF NEW.accepted_account_id IS DISTINCT FROM OLD.accepted_account_id OR NEW.accepted_at IS DISTINCT FROM OLD.accepted_at THEN
        IF OLD.accepted_at IS NOT NULL OR OLD.revoked_at IS NOT NULL OR NEW.accepted_at IS NULL
           OR NOT people.account_invitation_recipient(OLD.id, true) OR NOT people.account_invitation_author_valid(OLD.id)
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
CREATE TRIGGER check_account_invitation_transition BEFORE UPDATE ON people.account_invitation
FOR EACH ROW EXECUTE FUNCTION people.check_account_invitation_transition();

-- Ending a link is final for the application account.
CREATE FUNCTION people.check_person_account() RETURNS trigger
LANGUAGE plpgsql SECURITY DEFINER SET search_path = pg_catalog AS $$
BEGIN
    IF session_user = 'ribolov_app' AND NEW.ended_at IS DISTINCT FROM OLD.ended_at
       AND (OLD.ended_at IS NOT NULL OR NEW.ended_at IS NULL) THEN
        RAISE EXCEPTION 'Invalid account link change' USING ERRCODE = '42501';
    END IF;
    RETURN NEW;
END $$;
CREATE TRIGGER check_person_account BEFORE UPDATE ON people.person_account
FOR EACH ROW EXECUTE FUNCTION people.check_person_account();
