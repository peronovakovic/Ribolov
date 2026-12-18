-- The emblem of an organization: one small raster image, shown beside its name to the people working for it.
-- Its own table keeps the image out of every read of the organization.
CREATE TABLE organizations.organization_emblem (
    organization_id uuid PRIMARY KEY REFERENCES organizations.organization(id),
    version bigint NOT NULL DEFAULT 0,
    content_type varchar(20) NOT NULL CHECK (content_type IN ('image/png', 'image/jpeg', 'image/webp')),
    content bytea NOT NULL CHECK (octet_length(content) BETWEEN 1 AND 262144),
    updated_at timestamptz NOT NULL
);

ALTER TABLE organizations.organization_emblem ENABLE ROW LEVEL SECURITY;
GRANT SELECT, INSERT, UPDATE, DELETE ON organizations.organization_emblem TO ribolov_app;

-- Read by whoever may read the organization itself; changed by the same administrators who may edit it.
CREATE POLICY emblem_read ON organizations.organization_emblem FOR SELECT TO ribolov_app
USING (access.can_read_organization(organization_id));
CREATE POLICY emblem_insert ON organizations.organization_emblem FOR INSERT TO ribolov_app
WITH CHECK (access.admin_is_fresh() AND EXISTS (SELECT 1 FROM access.admin_context() c
    WHERE c.role = 'SYSTEM_ADMIN' OR c.organization_id = organization_emblem.organization_id));
CREATE POLICY emblem_update ON organizations.organization_emblem FOR UPDATE TO ribolov_app
USING (access.admin_is_fresh() AND EXISTS (SELECT 1 FROM access.admin_context() c
    WHERE c.role = 'SYSTEM_ADMIN' OR c.organization_id = organization_emblem.organization_id))
WITH CHECK (access.admin_is_fresh() AND EXISTS (SELECT 1 FROM access.admin_context() c
    WHERE c.role = 'SYSTEM_ADMIN' OR c.organization_id = organization_emblem.organization_id));
CREATE POLICY emblem_delete ON organizations.organization_emblem FOR DELETE TO ribolov_app
USING (access.admin_is_fresh() AND EXISTS (SELECT 1 FROM access.admin_context() c
    WHERE c.role = 'SYSTEM_ADMIN' OR c.organization_id = organization_emblem.organization_id));
