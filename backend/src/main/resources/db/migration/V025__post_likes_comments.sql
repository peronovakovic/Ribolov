-- Likes and comments on posts. Every signed-in user likes a shown post once and comments on it; everyone reading the
-- home page or the web site sees the likes and the comments. A user takes back their own like and removes their own
-- comment; the administrator of the post's association removes any comment on it. A removed comment stays recorded.

CREATE TABLE posts.post_like (
    id uuid PRIMARY KEY,
    post_id uuid NOT NULL REFERENCES posts.post(id),
    user_id uuid NOT NULL REFERENCES access.application_user(id),
    created_at timestamptz NOT NULL,
    CONSTRAINT uq_post_like UNIQUE (post_id, user_id)
);
CREATE INDEX ix_post_like_user ON posts.post_like(user_id);

CREATE TABLE posts.post_comment (
    id uuid PRIMARY KEY,
    version bigint NOT NULL DEFAULT 0,
    post_id uuid NOT NULL REFERENCES posts.post(id),
    author_id uuid NOT NULL REFERENCES access.application_user(id),
    -- The author's name when they commented, as on the post itself.
    author_name varchar(240) NOT NULL CHECK (length(btrim(author_name)) > 0),
    text varchar(1000) NOT NULL CHECK (length(btrim(text)) > 0),
    created_at timestamptz NOT NULL,
    removed_at timestamptz,
    removed_by_author boolean,
    removed_by_id uuid REFERENCES access.role_assignment(id),
    CONSTRAINT ck_comment_removal CHECK (
        (removed_at IS NULL AND removed_by_author IS NULL AND removed_by_id IS NULL)
        OR (removed_at IS NOT NULL AND removed_by_author AND removed_by_id IS NULL)
        OR (removed_at IS NOT NULL AND NOT removed_by_author AND removed_by_id IS NOT NULL))
);
CREATE INDEX ix_post_comment_post ON posts.post_comment(post_id, created_at) WHERE removed_at IS NULL;
CREATE INDEX ix_post_comment_author ON posts.post_comment(author_id);
CREATE INDEX ix_post_comment_removed_by ON posts.post_comment(removed_by_id);

-- A comment is only removed, once: by its author, or by the administrator of the post's association.
CREATE FUNCTION posts.check_comment() RETURNS trigger
LANGUAGE plpgsql SECURITY DEFINER SET search_path = pg_catalog AS $$
BEGIN
    IF OLD.removed_at IS NOT NULL OR NEW.removed_at IS NULL THEN
        RAISE EXCEPTION 'A comment is only removed, once' USING ERRCODE = '42501';
    ELSIF NOT NEW.removed_by_author AND NOT EXISTS (SELECT 1 FROM access.role_assignment r JOIN posts.post p ON p.id = OLD.post_id
            WHERE r.id = NEW.removed_by_id AND r.organization_id = p.organization_id AND r.role = 'ASSOCIATION_ADMIN') THEN
        RAISE EXCEPTION 'A comment is removed by its author or by the administrator of the association' USING ERRCODE = '42501';
    END IF;
    RETURN NEW;
END $$;
CREATE TRIGGER check_comment BEFORE UPDATE ON posts.post_comment FOR EACH ROW EXECUTE FUNCTION posts.check_comment();

-- The profile photo of a user with a shown comment is shown beside it, as beside a shown post.
CREATE OR REPLACE FUNCTION posts.shown_author(target uuid) RETURNS boolean
LANGUAGE sql STABLE SECURITY DEFINER SET search_path = pg_catalog AS $$
    SELECT EXISTS (SELECT 1 FROM posts.post p WHERE p.author_id = target AND p.removed_at IS NULL
            AND organizations.site_association(p.organization_id))
        OR EXISTS (SELECT 1 FROM posts.post_comment c JOIN posts.post p ON p.id = c.post_id
            WHERE c.author_id = target AND c.removed_at IS NULL AND p.removed_at IS NULL
            AND organizations.site_association(p.organization_id))
$$;
REVOKE ALL ON FUNCTION posts.check_comment() FROM PUBLIC;

ALTER TABLE posts.post_like ENABLE ROW LEVEL SECURITY;
ALTER TABLE posts.post_comment ENABLE ROW LEVEL SECURITY;
GRANT SELECT, INSERT, DELETE ON posts.post_like TO ribolov_app;
GRANT SELECT, INSERT ON posts.post_comment TO ribolov_app;
GRANT UPDATE (removed_at, removed_by_author, removed_by_id, version) ON posts.post_comment TO ribolov_app;

-- Likes: everyone reading the site sees those of shown posts; a user gives and takes back their own on a shown post.
CREATE POLICY like_site_read ON posts.post_like FOR SELECT TO ribolov_app
USING (access.site_reader() AND posts.site_post(post_id));
CREATE POLICY like_own_read ON posts.post_like FOR SELECT TO ribolov_app
USING (access.own_account_mode() AND user_id = access.own_user());
CREATE POLICY like_own_insert ON posts.post_like FOR INSERT TO ribolov_app
WITH CHECK (access.own_account_mode() AND user_id = access.own_user() AND posts.site_post(post_id));
CREATE POLICY like_own_delete ON posts.post_like FOR DELETE TO ribolov_app
USING (access.own_account_mode() AND user_id = access.own_user());

-- Comments: everyone reading the site sees those on shown posts; a user writes and removes their own; the administrator
-- of the post's association removes any on it.
CREATE POLICY comment_site_read ON posts.post_comment FOR SELECT TO ribolov_app
USING (access.site_reader() AND posts.site_post(post_id));
CREATE POLICY comment_own_read ON posts.post_comment FOR SELECT TO ribolov_app
USING (access.own_account_mode() AND author_id = access.own_user());
CREATE POLICY comment_own_insert ON posts.post_comment FOR INSERT TO ribolov_app
WITH CHECK (access.own_account_mode() AND author_id = access.own_user() AND removed_at IS NULL AND posts.site_post(post_id));
CREATE POLICY comment_own_update ON posts.post_comment FOR UPDATE TO ribolov_app
USING (access.own_account_mode() AND author_id = access.own_user())
WITH CHECK (access.own_account_mode() AND author_id = access.own_user() AND removed_by_author);
CREATE POLICY comment_moderated_read ON posts.post_comment FOR SELECT TO ribolov_app
USING (posts.moderated_post(post_id));
CREATE POLICY comment_moderated_update ON posts.post_comment FOR UPDATE TO ribolov_app
USING (posts.moderated_post(post_id))
WITH CHECK (NOT removed_by_author AND EXISTS (SELECT 1 FROM access.operational_context() c
    WHERE c.assignment_id = removed_by_id AND c.role = 'ASSOCIATION_ADMIN'));
