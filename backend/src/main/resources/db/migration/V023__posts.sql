-- Posts: any signed-in user publishes photos, videos or both with a description, marked with the fishing association
-- they are about. A post cannot be published without an association. It is shown on the web site of that association.
-- The author removes their own post; the administrator of the marked association removes a post from its site.
-- The files are kept outside the database; a post keeps their metadata and its storage key.

CREATE SCHEMA IF NOT EXISTS posts;
GRANT USAGE ON SCHEMA posts TO ribolov_app;

CREATE TABLE posts.post (
    id uuid PRIMARY KEY,
    version bigint NOT NULL DEFAULT 0,
    author_id uuid NOT NULL REFERENCES access.application_user(id),
    -- The author's name when the post was published; the site shows it without reading accounts.
    author_name varchar(240) NOT NULL CHECK (length(btrim(author_name)) > 0),
    -- The association the post is about; required, so a post cannot be published without it.
    organization_id uuid NOT NULL REFERENCES organizations.organization(id),
    description varchar(2000) NOT NULL CHECK (length(btrim(description)) > 0),
    created_at timestamptz NOT NULL,
    -- A removed post is no longer shown; it is never deleted.
    removed_at timestamptz,
    removed_by_author boolean,
    removed_by_id uuid REFERENCES access.role_assignment(id),
    removal_reason varchar(500) CHECK (length(btrim(removal_reason)) > 0),
    CONSTRAINT ck_post_removal CHECK (
        (removed_at IS NULL AND removed_by_author IS NULL AND removed_by_id IS NULL AND removal_reason IS NULL)
        OR (removed_at IS NOT NULL AND removed_by_author AND removed_by_id IS NULL)
        OR (removed_at IS NOT NULL AND NOT removed_by_author AND removed_by_id IS NOT NULL AND removal_reason IS NOT NULL))
);
CREATE INDEX ix_post_organization ON posts.post(organization_id, created_at DESC) WHERE removed_at IS NULL;
CREATE INDEX ix_post_author ON posts.post(author_id);
CREATE INDEX ix_post_removed_by ON posts.post(removed_by_id);

CREATE TABLE posts.post_media (
    id uuid PRIMARY KEY,
    post_id uuid NOT NULL REFERENCES posts.post(id),
    position integer NOT NULL CHECK (position BETWEEN 0 AND 9),
    kind varchar(10) NOT NULL CHECK (kind IN ('IMAGE', 'VIDEO')),
    content_type varchar(30) NOT NULL CHECK (content_type IN ('image/png', 'image/jpeg', 'image/webp', 'video/mp4', 'video/webm', 'video/quicktime')),
    size_bytes bigint NOT NULL CHECK (size_bytes > 0 AND size_bytes <= 52428800),
    storage_key varchar(100) NOT NULL UNIQUE CHECK (storage_key ~ '^[0-9a-f-]{36}$'),
    CONSTRAINT ck_media_kind CHECK ((kind = 'IMAGE') = (content_type LIKE 'image/%')),
    CONSTRAINT ck_media_image_size CHECK (kind = 'VIDEO' OR size_bytes <= 5242880),
    CONSTRAINT uq_media_position UNIQUE (post_id, position)
);

-- A post has at least one photo or video when its transaction commits.
CREATE FUNCTION posts.check_post_media() RETURNS trigger
LANGUAGE plpgsql SECURITY DEFINER SET search_path = pg_catalog AS $$
BEGIN
    IF NOT EXISTS (SELECT 1 FROM posts.post_media m WHERE m.post_id = NEW.id) THEN
        RAISE EXCEPTION 'A post has at least one photo or video' USING ERRCODE = '23514';
    END IF;
    RETURN NULL;
END $$;
CREATE CONSTRAINT TRIGGER check_post_media AFTER INSERT ON posts.post DEFERRABLE INITIALLY DEFERRED
FOR EACH ROW EXECUTE FUNCTION posts.check_post_media();

-- A post is marked with an active association; its media are added only with the post and never changed.
CREATE FUNCTION posts.check_post() RETURNS trigger
LANGUAGE plpgsql SECURITY DEFINER SET search_path = pg_catalog AS $$
BEGIN
    IF TG_OP = 'INSERT' THEN
        IF NEW.removed_at IS NOT NULL OR NOT EXISTS (SELECT 1 FROM organizations.organization o
                WHERE o.id = NEW.organization_id AND o.type = 'ASSOCIATION' AND o.status = 'ACTIVE') THEN
            RAISE EXCEPTION 'A post is marked with an active fishing association' USING ERRCODE = '23514';
        END IF;
    ELSIF OLD.removed_at IS NOT NULL OR NEW.removed_at IS NULL THEN
        RAISE EXCEPTION 'A post is only removed, once' USING ERRCODE = '42501';
    ELSIF NOT NEW.removed_by_author AND NOT EXISTS (SELECT 1 FROM access.role_assignment r
            WHERE r.id = NEW.removed_by_id AND r.organization_id = OLD.organization_id AND r.role = 'ASSOCIATION_ADMIN') THEN
        RAISE EXCEPTION 'A post is removed by its author or by the administrator of its association' USING ERRCODE = '42501';
    END IF;
    RETURN NEW;
END $$;
CREATE TRIGGER check_post BEFORE INSERT OR UPDATE ON posts.post FOR EACH ROW EXECUTE FUNCTION posts.check_post();

CREATE FUNCTION posts.check_media() RETURNS trigger
LANGUAGE plpgsql SECURITY DEFINER SET search_path = pg_catalog AS $$
BEGIN
    -- The application writes the files first and the post with its media in one transaction right after.
    IF NOT EXISTS (SELECT 1 FROM posts.post p WHERE p.id = NEW.post_id AND p.removed_at IS NULL
            AND p.created_at > CURRENT_TIMESTAMP - interval '10 minutes') THEN
        RAISE EXCEPTION 'Media are added only together with their post' USING ERRCODE = '42501';
    END IF;
    RETURN NEW;
END $$;
CREATE TRIGGER check_media BEFORE INSERT ON posts.post_media FOR EACH ROW EXECUTE FUNCTION posts.check_media();

-- The caller's own post, for adding its media.
CREATE FUNCTION posts.own_post(target uuid) RETURNS boolean
LANGUAGE sql STABLE SECURITY DEFINER SET search_path = pg_catalog AS $$
    SELECT EXISTS (SELECT 1 FROM posts.post p WHERE p.id = target AND p.author_id = access.own_user())
$$;
-- A post shown on the web site: not removed and marked with an active association.
CREATE FUNCTION posts.site_post(target uuid) RETURNS boolean
LANGUAGE sql STABLE SECURITY DEFINER SET search_path = pg_catalog AS $$
    SELECT EXISTS (SELECT 1 FROM posts.post p WHERE p.id = target AND p.removed_at IS NULL
        AND organizations.site_association(p.organization_id))
$$;
-- A post marked with the association of the administrator acting in this transaction.
CREATE FUNCTION posts.moderated_post(target uuid) RETURNS boolean
LANGUAGE sql STABLE SECURITY DEFINER SET search_path = pg_catalog AS $$
    SELECT EXISTS (SELECT 1 FROM posts.post p JOIN access.operational_context() c ON c.organization_id = p.organization_id
        WHERE p.id = target AND c.role = 'ASSOCIATION_ADMIN')
$$;
REVOKE ALL ON FUNCTION posts.check_post_media(), posts.check_post(), posts.check_media(), posts.own_post(uuid),
    posts.site_post(uuid), posts.moderated_post(uuid) FROM PUBLIC;
GRANT EXECUTE ON FUNCTION posts.own_post(uuid), posts.site_post(uuid), posts.moderated_post(uuid) TO ribolov_app;

ALTER TABLE posts.post ENABLE ROW LEVEL SECURITY;
ALTER TABLE posts.post_media ENABLE ROW LEVEL SECURITY;
GRANT SELECT, INSERT ON posts.post, posts.post_media TO ribolov_app;
-- Only the removal changes a post; nothing is deleted.
GRANT UPDATE (removed_at, removed_by_author, removed_by_id, removal_reason, version) ON posts.post TO ribolov_app;

-- Every signed-in user reads the posts of the site; the author reads and removes their own; the administrator of the
-- marked association reads and removes the posts of its site.
CREATE POLICY post_site_read ON posts.post FOR SELECT TO ribolov_app
USING (access.site_reader() AND posts.site_post(id));
CREATE POLICY post_own_read ON posts.post FOR SELECT TO ribolov_app
USING (access.own_account_mode() AND author_id = access.own_user());
CREATE POLICY post_moderated_read ON posts.post FOR SELECT TO ribolov_app
USING (posts.moderated_post(id));
CREATE POLICY post_own_insert ON posts.post FOR INSERT TO ribolov_app
WITH CHECK (access.own_account_mode() AND author_id = access.own_user());
CREATE POLICY post_own_update ON posts.post FOR UPDATE TO ribolov_app
USING (access.own_account_mode() AND author_id = access.own_user())
WITH CHECK (access.own_account_mode() AND author_id = access.own_user() AND removed_by_author);
CREATE POLICY post_moderated_update ON posts.post FOR UPDATE TO ribolov_app
USING (posts.moderated_post(id))
WITH CHECK (NOT removed_by_author AND EXISTS (SELECT 1 FROM access.operational_context() c
    WHERE c.assignment_id = removed_by_id AND c.role = 'ASSOCIATION_ADMIN' AND c.organization_id = post.organization_id));

CREATE POLICY media_site_read ON posts.post_media FOR SELECT TO ribolov_app
USING (access.site_reader() AND posts.site_post(post_id));
CREATE POLICY media_own_read ON posts.post_media FOR SELECT TO ribolov_app
USING (access.own_account_mode() AND posts.own_post(post_id));
CREATE POLICY media_own_insert ON posts.post_media FOR INSERT TO ribolov_app
WITH CHECK (access.own_account_mode() AND posts.own_post(post_id));
