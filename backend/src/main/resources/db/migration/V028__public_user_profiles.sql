-- Every active user has a public profile, as on a social network: every signed-in user reading the web site finds any
-- active user by name and sees their name, profile photo, shown posts and the associations whose member they are
-- today. Nothing else of an account is shown, and deactivated accounts are found by nobody.

CREATE FUNCTION access.public_user(target uuid) RETURNS boolean
LANGUAGE sql STABLE SECURITY DEFINER SET search_path = pg_catalog AS $$
    SELECT EXISTS (SELECT 1 FROM access.application_user u WHERE u.id = target AND u.active)
$$;
REVOKE ALL ON FUNCTION access.public_user(uuid) FROM PUBLIC;
GRANT EXECUTE ON FUNCTION access.public_user(uuid) TO ribolov_app;

-- The name of an active user, for their public profile.
CREATE FUNCTION access.public_user_name(target uuid) RETURNS varchar
LANGUAGE sql STABLE SECURITY DEFINER SET search_path = pg_catalog AS $$
    SELECT u.display_name FROM access.application_user u WHERE access.site_reader() AND u.id = target AND u.active
$$;
REVOKE ALL ON FUNCTION access.public_user_name(uuid) FROM PUBLIC;
GRANT EXECUTE ON FUNCTION access.public_user_name(uuid) TO ribolov_app;

-- Active users whose name holds the search, by name; the caller folds the search to lower case without diacritics
-- and with đ as dj, and the name is folded the same way here.
CREATE FUNCTION access.search_users(term varchar, size integer) RETURNS TABLE (id uuid, name varchar)
LANGUAGE sql STABLE SECURITY DEFINER SET search_path = pg_catalog AS $$
    SELECT u.id, u.display_name FROM access.application_user u
    WHERE access.site_reader() AND u.active AND length(term) > 0
      AND replace(replace(replace(replace(replace(lower(u.display_name), 'š', 's'), 'č', 'c'), 'ć', 'c'), 'ž', 'z'), 'đ', 'dj')
          LIKE '%' || replace(replace(replace(term, '\', '\\'), '%', '\%'), '_', '\_') || '%'
    ORDER BY lower(u.display_name), u.id
    LIMIT least(greatest(size, 0), 50)
$$;
REVOKE ALL ON FUNCTION access.search_users(varchar, integer) FROM PUBLIC;
GRANT EXECUTE ON FUNCTION access.search_users(varchar, integer) TO ribolov_app;

-- The photo of every active user is shown with their public profile.
DROP POLICY photo_post_author_read ON access.account_photo;
CREATE POLICY photo_public_read ON access.account_photo FOR SELECT TO ribolov_app
USING (access.site_reader() AND access.public_user(user_id));

-- So are the associations whose member they are today.
CREATE OR REPLACE FUNCTION membership.public_memberships(target uuid) RETURNS TABLE (id uuid, name varchar)
LANGUAGE sql STABLE SECURITY DEFINER SET search_path = pg_catalog AS $$
    SELECT DISTINCT o.id, o.name
    FROM people.person_account a
    JOIN membership.membership m ON m.person_id = a.person_id
    JOIN organizations.organization o ON o.id = m.organization_id
    WHERE access.site_reader() AND access.public_user(target)
      AND a.user_id = target AND a.ended_at IS NULL
      AND m.status = 'APPROVED'
      AND m.start_date <= (CURRENT_TIMESTAMP AT TIME ZONE 'Europe/Sarajevo')::date
      AND m.end_date > (CURRENT_TIMESTAMP AT TIME ZONE 'Europe/Sarajevo')::date
    ORDER BY o.name
$$;
