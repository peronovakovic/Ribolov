-- The personal profile of a signed-in user: their photo, their name and the associations whose member they are now,
-- or "guest" when they are a member of none. The profile is the user's own: it is read and changed with the caller's
-- identity and no role selected (ribolov.own_account = on), apart from every record of an association.

-- The transaction acts for the signed-in user themselves, with no role, address or link.
CREATE FUNCTION access.own_account_mode() RETURNS boolean
LANGUAGE sql STABLE SECURITY DEFINER SET search_path = pg_catalog AS $$
    SELECT current_setting('ribolov.own_account', true) IS NOT DISTINCT FROM 'on'
       AND coalesce(current_setting('ribolov.issuer', true), '') <> ''
       AND coalesce(current_setting('ribolov.subject', true), '') <> ''
       AND coalesce(current_setting('ribolov.assignment_id', true), '') = ''
       AND coalesce(current_setting('ribolov.operation_assignment_id', true), '') = ''
$$;

-- The caller's own active local account; null while they have none or it was deactivated.
CREATE FUNCTION access.own_user() RETURNS uuid
LANGUAGE sql STABLE SECURITY DEFINER SET search_path = pg_catalog AS $$
    SELECT u.id FROM access.application_user u
    WHERE u.issuer = current_setting('ribolov.issuer', true) AND u.subject = current_setting('ribolov.subject', true) AND u.active
$$;

-- Whether the caller's local account was deactivated; such an account is never reopened or replaced.
CREATE FUNCTION access.own_account_closed() RETURNS boolean
LANGUAGE sql STABLE SECURITY DEFINER SET search_path = pg_catalog AS $$
    SELECT EXISTS (SELECT 1 FROM access.application_user u WHERE u.issuer = current_setting('ribolov.issuer', true)
        AND u.subject = current_setting('ribolov.subject', true) AND NOT u.active)
$$;

-- The person that the caller's account represents now; null while it represents none.
CREATE FUNCTION people.own_person() RETURNS uuid
LANGUAGE sql STABLE SECURITY DEFINER SET search_path = pg_catalog AS $$
    SELECT a.person_id FROM people.person_account a WHERE a.user_id = access.own_user() AND a.ended_at IS NULL
$$;

-- An association in which the caller's person has a membership.
CREATE FUNCTION membership.own_association(target uuid) RETURNS boolean
LANGUAGE sql STABLE SECURITY DEFINER SET search_path = pg_catalog AS $$
    SELECT EXISTS (SELECT 1 FROM membership.membership m WHERE m.organization_id = target AND m.person_id = people.own_person())
$$;

REVOKE ALL ON FUNCTION access.own_account_mode(), access.own_user(), access.own_account_closed(), people.own_person(), membership.own_association(uuid) FROM PUBLIC;
GRANT EXECUTE ON FUNCTION access.own_account_mode(), access.own_user(), access.own_account_closed(), people.own_person(), membership.own_association(uuid) TO ribolov_app;

-- One small raster image of the account, kept apart so that reading an account never loads it.
CREATE TABLE access.account_photo (
    user_id uuid PRIMARY KEY REFERENCES access.application_user(id),
    version bigint NOT NULL DEFAULT 0,
    content_type varchar(20) NOT NULL CHECK (content_type IN ('image/png', 'image/jpeg', 'image/webp')),
    content bytea NOT NULL CHECK (octet_length(content) BETWEEN 1 AND 262144),
    updated_at timestamptz NOT NULL
);
ALTER TABLE access.account_photo ENABLE ROW LEVEL SECURITY;
GRANT SELECT, INSERT, UPDATE, DELETE ON access.account_photo TO ribolov_app;

-- Only the user themselves sees and changes their photo.
CREATE POLICY photo_own_read ON access.account_photo FOR SELECT TO ribolov_app
USING (access.own_account_mode() AND user_id = access.own_user());
CREATE POLICY photo_own_insert ON access.account_photo FOR INSERT TO ribolov_app
WITH CHECK (access.own_account_mode() AND user_id = access.own_user());
CREATE POLICY photo_own_update ON access.account_photo FOR UPDATE TO ribolov_app
USING (access.own_account_mode() AND user_id = access.own_user())
WITH CHECK (access.own_account_mode() AND user_id = access.own_user());
CREATE POLICY photo_own_delete ON access.account_photo FOR DELETE TO ribolov_app
USING (access.own_account_mode() AND user_id = access.own_user());

-- A user who signed in but has no local account yet gets one when they first set a photo. The account has no role and
-- grants nothing.
CREATE POLICY account_own_insert ON access.application_user FOR INSERT TO ribolov_app
WITH CHECK (access.own_account_mode() AND issuer = current_setting('ribolov.issuer', true)
    AND subject = current_setting('ribolov.subject', true) AND active);

-- The profile reads the person the account represents, their memberships and the names of those associations.
CREATE POLICY person_own_read ON people.person FOR SELECT TO ribolov_app
USING (access.own_account_mode() AND id = people.own_person());
CREATE POLICY membership_own_read ON membership.membership FOR SELECT TO ribolov_app
USING (access.own_account_mode() AND person_id = people.own_person());
CREATE POLICY organization_own_read ON organizations.organization FOR SELECT TO ribolov_app
USING (access.own_account_mode() AND membership.own_association(id));
