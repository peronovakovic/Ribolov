-- The author of a post is shown with their profile photo, like a social network: every signed-in user reading the web
-- site or the home page sees the photo of a user who has at least one shown post. Other photos stay their owner's.

CREATE FUNCTION posts.shown_author(target uuid) RETURNS boolean
LANGUAGE sql STABLE SECURITY DEFINER SET search_path = pg_catalog AS $$
    SELECT EXISTS (SELECT 1 FROM posts.post p WHERE p.author_id = target AND p.removed_at IS NULL
        AND organizations.site_association(p.organization_id))
$$;
REVOKE ALL ON FUNCTION posts.shown_author(uuid) FROM PUBLIC;
GRANT EXECUTE ON FUNCTION posts.shown_author(uuid) TO ribolov_app;

CREATE POLICY photo_post_author_read ON access.account_photo FOR SELECT TO ribolov_app
USING (access.site_reader() AND posts.shown_author(user_id));
