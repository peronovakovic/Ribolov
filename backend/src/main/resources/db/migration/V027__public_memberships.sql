-- The public profile of a user shows the associations whose member they are today, as their own profile does: to every
-- signed-in user reading the web site, for a user shown there by a post, comment or like. Nothing else of the
-- membership is shown.
CREATE FUNCTION membership.public_memberships(target uuid) RETURNS TABLE (id uuid, name varchar)
LANGUAGE sql STABLE SECURITY DEFINER SET search_path = pg_catalog AS $$
    SELECT DISTINCT o.id, o.name
    FROM people.person_account a
    JOIN membership.membership m ON m.person_id = a.person_id
    JOIN organizations.organization o ON o.id = m.organization_id
    WHERE access.site_reader() AND posts.shown_author(target)
      AND a.user_id = target AND a.ended_at IS NULL
      AND m.status = 'APPROVED'
      AND m.start_date <= (CURRENT_TIMESTAMP AT TIME ZONE 'Europe/Sarajevo')::date
      AND m.end_date > (CURRENT_TIMESTAMP AT TIME ZONE 'Europe/Sarajevo')::date
    ORDER BY o.name
$$;
REVOKE ALL ON FUNCTION membership.public_memberships(uuid) FROM PUBLIC;
GRANT EXECUTE ON FUNCTION membership.public_memberships(uuid) TO ribolov_app;
