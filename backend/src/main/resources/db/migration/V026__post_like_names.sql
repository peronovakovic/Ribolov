-- Everyone who sees a post sees who likes it, as on a social network: a like keeps the user's name when they gave it,
-- as a post and a comment keep their author's, and the user's profile photo is shown beside it.

ALTER TABLE posts.post_like ADD COLUMN user_name varchar(240);
UPDATE posts.post_like l SET user_name = u.display_name FROM access.application_user u WHERE u.id = l.user_id;
ALTER TABLE posts.post_like ALTER COLUMN user_name SET NOT NULL,
    ADD CONSTRAINT ck_post_like_user_name CHECK (length(btrim(user_name)) > 0);

-- The profile photo and the public profile of a user who likes a shown post are shown as well.
CREATE OR REPLACE FUNCTION posts.shown_author(target uuid) RETURNS boolean
LANGUAGE sql STABLE SECURITY DEFINER SET search_path = pg_catalog AS $$
    SELECT EXISTS (SELECT 1 FROM posts.post p WHERE p.author_id = target AND p.removed_at IS NULL
            AND organizations.site_association(p.organization_id))
        OR EXISTS (SELECT 1 FROM posts.post_comment c JOIN posts.post p ON p.id = c.post_id
            WHERE c.author_id = target AND c.removed_at IS NULL AND p.removed_at IS NULL
            AND organizations.site_association(p.organization_id))
        OR EXISTS (SELECT 1 FROM posts.post_like l JOIN posts.post p ON p.id = l.post_id
            WHERE l.user_id = target AND p.removed_at IS NULL AND organizations.site_association(p.organization_id))
$$;
