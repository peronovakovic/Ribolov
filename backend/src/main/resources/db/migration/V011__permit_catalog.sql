-- Permit catalog: products of an issuing association and versions of their terms. A version is a draft of the
-- administrator until it is published; a published version never changes (DOZ-01 to DOZ-03).

CREATE TABLE permits.permit_product (
    id uuid PRIMARY KEY,
    version bigint NOT NULL DEFAULT 0,
    -- The issuer: one association per product (ODL-07).
    organization_id uuid NOT NULL,
    created_by_id uuid NOT NULL,
    created_at timestamptz NOT NULL,
    -- A retired product is no longer offered; its versions stay as history.
    retired_at timestamptz,
    retired_by_id uuid,
    CONSTRAINT fk_product_organization FOREIGN KEY (organization_id) REFERENCES organizations.organization(id),
    CONSTRAINT fk_product_author FOREIGN KEY (created_by_id) REFERENCES access.role_assignment(id),
    CONSTRAINT fk_product_retired_by FOREIGN KEY (retired_by_id) REFERENCES access.role_assignment(id),
    CONSTRAINT ck_product_retirement CHECK (num_nonnulls(retired_at, retired_by_id) IN (0, 2))
);
CREATE INDEX ix_product_organization ON permits.permit_product(organization_id);
CREATE INDEX ix_product_author ON permits.permit_product(created_by_id);
CREATE INDEX ix_product_retired_by ON permits.permit_product(retired_by_id);

-- A published version is offered from valid_from until valid_until, or until the next published version of the
-- product starts. Both are business dates (Europe/Sarajevo); valid_until is the first day no longer offered.
CREATE TABLE permits.product_version (
    id uuid PRIMARY KEY,
    version bigint NOT NULL DEFAULT 0,
    product_id uuid NOT NULL,
    name varchar(120) NOT NULL CHECK (length(btrim(name)) > 0),
    purpose varchar(20) NOT NULL CHECK (purpose IN ('STANDARD', 'TOURIST')),
    membership_required boolean NOT NULL,
    -- In BAM. A free permit names the basis of the exemption.
    price numeric(10,2) NOT NULL CHECK (price >= 0),
    exemption_basis varchar(500) CHECK (length(btrim(exemption_basis)) > 0),
    duration varchar(20) NOT NULL CHECK (duration IN ('DAY', 'DATE_RANGE', 'CALENDAR_YEAR')),
    max_days integer CHECK (max_days BETWEEN 2 AND 365),
    valid_from date NOT NULL,
    valid_until date,
    terms varchar(4000) CHECK (length(btrim(terms)) > 0),
    created_by_id uuid NOT NULL,
    created_at timestamptz NOT NULL,
    published_at timestamptz,
    published_by_id uuid,
    CONSTRAINT fk_version_product FOREIGN KEY (product_id) REFERENCES permits.permit_product(id),
    CONSTRAINT fk_version_author FOREIGN KEY (created_by_id) REFERENCES access.role_assignment(id),
    CONSTRAINT fk_version_publisher FOREIGN KEY (published_by_id) REFERENCES access.role_assignment(id),
    CONSTRAINT ck_version_exemption CHECK ((price = 0) = (exemption_basis IS NOT NULL)),
    CONSTRAINT ck_version_range CHECK ((duration = 'DATE_RANGE') = (max_days IS NOT NULL)),
    CONSTRAINT ck_version_offer CHECK (valid_until IS NULL OR valid_until > valid_from),
    CONSTRAINT ck_version_publication CHECK (num_nonnulls(published_at, published_by_id) IN (0, 2))
);
CREATE INDEX ix_version_author ON permits.product_version(created_by_id);
CREATE INDEX ix_version_publisher ON permits.product_version(published_by_id);
-- Published versions of a product start on different days; a product has at most one draft.
CREATE UNIQUE INDEX uq_version_start ON permits.product_version(product_id, valid_from) WHERE published_at IS NOT NULL;
CREATE UNIQUE INDEX uq_version_draft ON permits.product_version(product_id) WHERE published_at IS NULL;

-- The fixed coverage of a version.
CREATE TABLE permits.product_version_area (
    version_id uuid NOT NULL,
    area_id uuid NOT NULL,
    CONSTRAINT pk_product_version_area PRIMARY KEY (version_id, area_id),
    CONSTRAINT fk_version_area_version FOREIGN KEY (version_id) REFERENCES permits.product_version(id),
    CONSTRAINT fk_version_area_area FOREIGN KEY (area_id) REFERENCES waters.fishing_area(id)
);
CREATE INDEX ix_version_area_area ON permits.product_version_area(area_id);

-- Whether the association manages the area from the first day of an offer to its end, or for good when the end is
-- null. Consecutive periods of jurisdiction count as one.
CREATE FUNCTION permits.offer_covered(target_area uuid, issuer uuid, first_day date, end_day date) RETURNS boolean
LANGUAGE sql STABLE SECURITY DEFINER SET search_path = pg_catalog AS $$
    SELECT coalesce((SELECT range_agg(tstzrange(j.valid_from, j.valid_until, '[)')) FROM waters.area_jurisdiction j
                     WHERE j.area_id = target_area AND j.organization_id = issuer)
                    @> tstzrange(first_day::timestamp AT TIME ZONE 'Europe/Sarajevo', end_day::timestamp AT TIME ZONE 'Europe/Sarajevo', '[)'),
                    false)
$$;
REVOKE ALL ON FUNCTION permits.offer_covered(uuid, uuid, date, date) FROM PUBLIC;

CREATE FUNCTION permits.check_product() RETURNS trigger
LANGUAGE plpgsql SECURITY DEFINER SET search_path = pg_catalog AS $$
BEGIN
    IF TG_OP = 'INSERT' THEN
        -- The administrator of an association opens a product of that association.
        IF NEW.retired_at IS NOT NULL OR NOT EXISTS (SELECT 1 FROM access.role_assignment r
                JOIN organizations.organization o ON o.id = r.organization_id
                WHERE r.id = NEW.created_by_id AND r.organization_id = NEW.organization_id
                  AND r.role = 'ASSOCIATION_ADMIN' AND o.type = 'ASSOCIATION') THEN
            RAISE EXCEPTION 'A product is opened by the administrator of its association' USING ERRCODE = '23514';
        END IF;
    ELSIF NEW.retired_at IS DISTINCT FROM OLD.retired_at OR NEW.retired_by_id IS DISTINCT FROM OLD.retired_by_id THEN
        -- Retiring is final, and the application account retires in the name of the acting administrator.
        IF OLD.retired_at IS NOT NULL OR NOT EXISTS (SELECT 1 FROM access.role_assignment r
                WHERE r.id = NEW.retired_by_id AND r.organization_id = OLD.organization_id AND r.role = 'ASSOCIATION_ADMIN')
           OR (session_user = 'ribolov_app' AND NOT EXISTS (SELECT 1 FROM access.operational_context() c
                WHERE c.assignment_id = NEW.retired_by_id)) THEN
            RAISE EXCEPTION 'Invalid product retirement' USING ERRCODE = '42501';
        END IF;
    END IF;
    RETURN NEW;
END $$;
CREATE TRIGGER check_product BEFORE INSERT OR UPDATE ON permits.permit_product
FOR EACH ROW EXECUTE FUNCTION permits.check_product();

CREATE FUNCTION permits.check_version() RETURNS trigger
LANGUAGE plpgsql SECURITY DEFINER SET search_path = pg_catalog AS $$
DECLARE
    issuer uuid;
    retired boolean;
BEGIN
    -- Waits for a retirement of the product in progress, and blocks one until this change is written.
    SELECT p.organization_id, p.retired_at IS NOT NULL INTO issuer, retired
    FROM permits.permit_product p WHERE p.id = NEW.product_id FOR UPDATE;
    IF TG_OP = 'INSERT' THEN
        -- A version starts as a draft of a product in sale, written by the administrator of the issuer.
        IF retired OR NEW.published_at IS NOT NULL OR NOT EXISTS (SELECT 1 FROM access.role_assignment r
                WHERE r.id = NEW.created_by_id AND r.organization_id = issuer AND r.role = 'ASSOCIATION_ADMIN') THEN
            RAISE EXCEPTION 'A version starts as a draft of the administrator of the issuer' USING ERRCODE = '23514';
        END IF;
        RETURN NEW;
    END IF;
    IF OLD.published_at IS NOT NULL OR NEW.product_id IS DISTINCT FROM OLD.product_id THEN
        RAISE EXCEPTION 'A published version never changes' USING ERRCODE = '42501';
    END IF;
    IF retired THEN
        RAISE EXCEPTION 'The draft of a retired product stays as it was' USING ERRCODE = '42501';
    END IF;
    IF NEW.published_at IS NOT NULL THEN
        -- Published by the administrator of the issuer in their own name, for a product in sale, from today on,
        -- with at least one area, every one of them managed by the issuer for the whole offer.
        IF retired OR NEW.valid_from < (CURRENT_TIMESTAMP AT TIME ZONE 'Europe/Sarajevo')::date
           OR NOT EXISTS (SELECT 1 FROM access.role_assignment r
                WHERE r.id = NEW.published_by_id AND r.organization_id = issuer AND r.role = 'ASSOCIATION_ADMIN')
           OR (session_user = 'ribolov_app' AND NOT EXISTS (SELECT 1 FROM access.operational_context() c
                WHERE c.assignment_id = NEW.published_by_id))
           OR NOT EXISTS (SELECT 1 FROM permits.product_version_area a WHERE a.version_id = NEW.id)
           OR EXISTS (SELECT 1 FROM permits.product_version_area a WHERE a.version_id = NEW.id
                AND NOT permits.offer_covered(a.area_id, issuer, NEW.valid_from, NEW.valid_until)) THEN
            RAISE EXCEPTION 'Invalid publication' USING ERRCODE = '23514';
        END IF;
    END IF;
    RETURN NEW;
END $$;
CREATE TRIGGER check_version BEFORE INSERT OR UPDATE ON permits.product_version
FOR EACH ROW EXECUTE FUNCTION permits.check_version();

CREATE FUNCTION permits.check_version_area() RETURNS trigger
LANGUAGE plpgsql SECURITY DEFINER SET search_path = pg_catalog AS $$
DECLARE
    target uuid := CASE WHEN TG_OP = 'DELETE' THEN OLD.version_id ELSE NEW.version_id END;
    editable boolean;
    issuer uuid;
BEGIN
    -- Waits for a publication in progress. The coverage of a published version, or of a draft of a retired product,
    -- never grows, and the application account never narrows it either.
    SELECT v.published_at IS NULL AND p.retired_at IS NULL, p.organization_id INTO editable, issuer
    FROM permits.product_version v JOIN permits.permit_product p ON p.id = v.product_id
    WHERE v.id = target FOR UPDATE OF v;
    IF NOT coalesce(editable, false) AND (TG_OP = 'INSERT' OR session_user = 'ribolov_app') THEN
        RAISE EXCEPTION 'The coverage of a published version never changes' USING ERRCODE = '42501';
    END IF;
    -- Only an area the issuer manages at some time can be chosen; publishing checks the whole offer.
    IF TG_OP = 'INSERT' AND NOT EXISTS (SELECT 1 FROM waters.area_jurisdiction j
            WHERE j.area_id = NEW.area_id AND j.organization_id = issuer) THEN
        RAISE EXCEPTION 'The issuer does not manage the area' USING ERRCODE = '23514';
    END IF;
    RETURN CASE WHEN TG_OP = 'DELETE' THEN OLD ELSE NEW END;
END $$;
CREATE TRIGGER check_version_area BEFORE INSERT OR DELETE ON permits.product_version_area
FOR EACH ROW EXECUTE FUNCTION permits.check_version_area();

-- Whether the acting staff member's association issues the product; optionally only its administrator.
CREATE FUNCTION permits.operational_product(target uuid, administrator boolean) RETURNS boolean
LANGUAGE sql STABLE SECURITY DEFINER SET search_path = pg_catalog AS $$
    SELECT EXISTS (SELECT 1 FROM access.operational_context() c
        JOIN permits.permit_product p ON p.organization_id = c.organization_id
        WHERE p.id = target AND (NOT administrator OR c.role = 'ASSOCIATION_ADMIN'))
$$;
-- Whether the acting staff member sees the version: operators see published ones, the administrator also the draft.
-- With administrator set, only the administrator qualifies.
CREATE FUNCTION permits.operational_version(target uuid, administrator boolean) RETURNS boolean
LANGUAGE sql STABLE SECURITY DEFINER SET search_path = pg_catalog AS $$
    SELECT EXISTS (SELECT 1 FROM access.operational_context() c
        JOIN permits.permit_product p ON p.organization_id = c.organization_id
        JOIN permits.product_version v ON v.product_id = p.id
        WHERE v.id = target AND (c.role = 'ASSOCIATION_ADMIN' OR (NOT administrator AND v.published_at IS NOT NULL)))
$$;
REVOKE ALL ON FUNCTION permits.operational_product(uuid, boolean), permits.operational_version(uuid, boolean) FROM PUBLIC;
GRANT EXECUTE ON FUNCTION permits.operational_product(uuid, boolean), permits.operational_version(uuid, boolean) TO ribolov_app;

ALTER TABLE permits.permit_product ENABLE ROW LEVEL SECURITY;
ALTER TABLE permits.product_version ENABLE ROW LEVEL SECURITY;
ALTER TABLE permits.product_version_area ENABLE ROW LEVEL SECURITY;

-- Nothing is deleted except an area removed from a draft. A product is only retired; a version changes while it is a draft.
REVOKE UPDATE, DELETE ON permits.permit_product, permits.product_version, permits.product_version_area FROM ribolov_app;
GRANT UPDATE(retired_at, retired_by_id, version) ON permits.permit_product TO ribolov_app;
GRANT UPDATE(name, purpose, membership_required, price, exemption_basis, duration, max_days, valid_from, valid_until, terms,
    published_at, published_by_id, version) ON permits.product_version TO ribolov_app;
GRANT DELETE ON permits.product_version_area TO ribolov_app;

-- Staff of the issuer read its products; only its administrator opens, changes and retires them.
CREATE POLICY product_read ON permits.permit_product FOR SELECT TO ribolov_app
USING (EXISTS (SELECT 1 FROM access.operational_context() c WHERE c.organization_id = permit_product.organization_id));
CREATE POLICY product_insert ON permits.permit_product FOR INSERT TO ribolov_app
WITH CHECK (EXISTS (SELECT 1 FROM access.operational_context() c WHERE c.role = 'ASSOCIATION_ADMIN'
    AND c.organization_id = permit_product.organization_id AND c.assignment_id = permit_product.created_by_id));
CREATE POLICY product_update ON permits.permit_product FOR UPDATE TO ribolov_app
USING (permits.operational_product(id, true)) WITH CHECK (permits.operational_product(id, true));

CREATE POLICY version_read ON permits.product_version FOR SELECT TO ribolov_app
USING (permits.operational_product(product_id, true)
    OR (published_at IS NOT NULL AND permits.operational_product(product_id, false)));
CREATE POLICY version_insert ON permits.product_version FOR INSERT TO ribolov_app
WITH CHECK (permits.operational_product(product_id, true)
    AND EXISTS (SELECT 1 FROM access.operational_context() c WHERE c.assignment_id = product_version.created_by_id));
CREATE POLICY version_update ON permits.product_version FOR UPDATE TO ribolov_app
USING (permits.operational_product(product_id, true)) WITH CHECK (permits.operational_product(product_id, true));

CREATE POLICY version_area_read ON permits.product_version_area FOR SELECT TO ribolov_app
USING (permits.operational_version(version_id, false));
CREATE POLICY version_area_insert ON permits.product_version_area FOR INSERT TO ribolov_app
WITH CHECK (permits.operational_version(version_id, true));
CREATE POLICY version_area_delete ON permits.product_version_area FOR DELETE TO ribolov_app
USING (permits.operational_version(version_id, true));

-- Association staff read the areas their association manages or managed, and the periods of that jurisdiction,
-- to put together and show the coverage of a product. Writing them stays with the system administrator.
CREATE FUNCTION waters.operational_area(target uuid) RETURNS boolean
LANGUAGE sql STABLE SECURITY DEFINER SET search_path = pg_catalog AS $$
    SELECT EXISTS (SELECT 1 FROM access.operational_context() c
        JOIN waters.area_jurisdiction j ON j.organization_id = c.organization_id WHERE j.area_id = target)
$$;
REVOKE ALL ON FUNCTION waters.operational_area(uuid) FROM PUBLIC;
GRANT EXECUTE ON FUNCTION waters.operational_area(uuid) TO ribolov_app;
CREATE POLICY area_operational_read ON waters.fishing_area FOR SELECT TO ribolov_app
USING (waters.operational_area(id));
CREATE POLICY jurisdiction_operational_read ON waters.area_jurisdiction FOR SELECT TO ribolov_app
USING (EXISTS (SELECT 1 FROM access.operational_context() c WHERE c.organization_id = area_jurisdiction.organization_id));
