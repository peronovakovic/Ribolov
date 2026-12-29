-- A person opens their own angler profile without an invitation (OSO-02). The profile proves nothing about identity: the
-- person starts UNVERIFIED, belongs to no association and is seen by none until they send it a request, and staff check
-- the identity before a permit is approved. The address is the one the sign-in system has verified, never one typed in.
--
-- The application turns the mode on for one transaction (ribolov.self_registration = on) together with the caller's
-- identity and verified address, and with no role selected.

CREATE FUNCTION access.self_registration() RETURNS boolean
LANGUAGE sql STABLE SECURITY DEFINER SET search_path = pg_catalog AS $$
    SELECT current_setting('ribolov.self_registration', true) IS NOT DISTINCT FROM 'on'
       AND coalesce(current_setting('ribolov.issuer', true), '') <> ''
       AND coalesce(current_setting('ribolov.subject', true), '') <> ''
       AND coalesce(current_setting('ribolov.verified_email', true), '') <> ''
       AND coalesce(current_setting('ribolov.assignment_id', true), '') = ''
       AND coalesce(current_setting('ribolov.operation_assignment_id', true), '') = ''
       AND NOT access.own_account_closed()
$$;

-- Whether the caller's account represents a person or ever did. An association that ended a link did so because the
-- account was connected wrongly, so the account does not get another person by itself.
CREATE FUNCTION people.own_account_used() RETURNS boolean
LANGUAGE sql STABLE SECURITY DEFINER SET search_path = pg_catalog AS $$
    SELECT EXISTS (SELECT 1 FROM people.person_account a WHERE people.own_account_user(a.user_id))
$$;

-- The caller may take only a person that nobody keeps or represents and that carries their own verified address, which
-- is the one they have just entered. A person recorded by an association is connected by invitation only.
CREATE FUNCTION people.self_registration_allowed(target_person uuid, target_user uuid) RETURNS boolean
LANGUAGE sql STABLE SECURITY DEFINER SET search_path = pg_catalog AS $$
    SELECT access.self_registration() AND people.own_account_user(target_user) AND NOT people.own_account_used()
       AND EXISTS (SELECT 1 FROM people.person p WHERE p.id = target_person AND p.identity_status = 'UNVERIFIED'
            AND p.email = current_setting('ribolov.verified_email', true))
       AND NOT EXISTS (SELECT 1 FROM people.person_registration g WHERE g.person_id = target_person)
       AND NOT EXISTS (SELECT 1 FROM people.person_account a WHERE a.person_id = target_person)
$$;

-- Staff introduce a new person only. One who opened their own profile comes to an association by their own request.
CREATE OR REPLACE FUNCTION people.person_is_unregistered(target uuid) RETURNS boolean
LANGUAGE sql STABLE SECURITY DEFINER SET search_path = pg_catalog AS $$
    SELECT NOT EXISTS (SELECT 1 FROM people.person_registration g WHERE g.person_id = target)
       AND NOT EXISTS (SELECT 1 FROM people.person_account a WHERE a.person_id = target)
$$;

REVOKE ALL ON FUNCTION access.self_registration(), people.own_account_used(),
    people.self_registration_allowed(uuid, uuid) FROM PUBLIC;
GRANT EXECUTE ON FUNCTION access.self_registration(), people.own_account_used(),
    people.self_registration_allowed(uuid, uuid) TO ribolov_app;

-- The account and its angler role, as when an invitation is accepted.
CREATE POLICY self_registration_user_read ON access.application_user FOR SELECT TO ribolov_app
USING (access.self_registration() AND people.own_account_user(id));
CREATE POLICY self_registration_user_insert ON access.application_user FOR INSERT TO ribolov_app
WITH CHECK (access.self_registration() AND issuer = current_setting('ribolov.issuer', true)
    AND subject = current_setting('ribolov.subject', true) AND active);
CREATE POLICY self_registration_role_read ON access.role_assignment FOR SELECT TO ribolov_app
USING (access.self_registration() AND people.own_account_user(user_id));
CREATE POLICY self_registration_role_insert ON access.role_assignment FOR INSERT TO ribolov_app
WITH CHECK (access.self_registration() AND role = 'ANGLER' AND organization_id IS NULL AND revoked_at IS NULL
    AND valid_until IS NULL AND people.own_account_user(user_id)
    AND valid_from BETWEEN CURRENT_TIMESTAMP AND clock_timestamp() + interval '30 seconds');

-- The person and the link of the account to it.
CREATE POLICY self_registration_person_insert ON people.person FOR INSERT TO ribolov_app
WITH CHECK (access.self_registration() AND NOT people.own_account_used() AND identity_status = 'UNVERIFIED'
    AND residence_country IS NOT NULL AND email = current_setting('ribolov.verified_email', true));
CREATE POLICY self_registration_account_insert ON people.person_account FOR INSERT TO ribolov_app
WITH CHECK (ended_at IS NULL AND people.self_registration_allowed(person_id, user_id));
