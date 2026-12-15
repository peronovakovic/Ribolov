-- Inspections recorded by wardens (KON-01 to KON-04). A saved inspection and its supplements never change. A warden
-- writes in an area in effect and reads its own; the administrator of the association reads them all and adds notes.
-- Operators read none (IZV-01). The schema fieldwork and its default privileges come from V001.

CREATE TABLE fieldwork.inspection (
    -- Chosen by the client before the first attempt to save, so that a repeated one is recognized (SIN-01, SIN-02).
    id uuid PRIMARY KEY,
    organization_id uuid NOT NULL,
    inspector_id uuid NOT NULL,
    authorization_id uuid NOT NULL,
    area_id uuid NOT NULL,
    location_method varchar(20) NOT NULL CHECK (location_method IN ('MANUAL')),
    document varchar(20) NOT NULL CHECK (document IN ('PERMIT', 'UNKNOWN_NUMBER', 'OLD_DOCUMENT', 'NOT_PRESENTED')),
    number_source varchar(20) CHECK (number_source IN ('QR', 'TYPED')),
    unknown_number varchar(20) CHECK (unknown_number ~ '^[0-9]{4}-[0-9]{6}$'),
    permit_id uuid,
    verdict varchar(30) CHECK (verdict IN ('VALID', 'NOT_COVERED', 'FISHING_BANNED', 'NOT_YET_VALID', 'EXPIRED', 'REVOKED')),
    checked_at timestamptz,
    finding varchar(20) NOT NULL CHECK (finding IN ('NO_IRREGULARITY', 'IRREGULARITY', 'INCONCLUSIVE')),
    irregularity varchar(30) CHECK (irregularity IN ('NO_VALID_PERMIT', 'ANOTHERS_PERMIT', 'PLACE_NOT_ALLOWED', 'GEAR_OR_METHOD', 'CATCH', 'OTHER')),
    note varchar(1000) CHECK (length(btrim(note)) > 0),
    recorded_at timestamptz NOT NULL,
    CONSTRAINT fk_inspection_organization FOREIGN KEY (organization_id) REFERENCES organizations.organization(id),
    CONSTRAINT fk_inspection_inspector FOREIGN KEY (inspector_id) REFERENCES access.application_user(id),
    CONSTRAINT fk_inspection_authorization FOREIGN KEY (authorization_id) REFERENCES access.territorial_authorization(id),
    CONSTRAINT fk_inspection_area FOREIGN KEY (area_id) REFERENCES waters.fishing_area(id),
    CONSTRAINT fk_inspection_permit FOREIGN KEY (permit_id) REFERENCES permits.permit(id),
    -- Only a known permit has a verdict, only a number has a source and a time of its check.
    CONSTRAINT ck_inspection_permit CHECK ((document = 'PERMIT') = (permit_id IS NOT NULL) AND (document = 'PERMIT') = (verdict IS NOT NULL)),
    CONSTRAINT ck_inspection_number CHECK ((document = 'UNKNOWN_NUMBER') = (unknown_number IS NOT NULL)
        AND (document IN ('PERMIT', 'UNKNOWN_NUMBER')) = (number_source IS NOT NULL)
        AND (document IN ('PERMIT', 'UNKNOWN_NUMBER')) = (checked_at IS NOT NULL)),
    CONSTRAINT ck_inspection_irregularity CHECK ((finding = 'IRREGULARITY') = (irregularity IS NOT NULL)),
    -- KON-02 and KP-26: everything but a valid permit without an irregularity is explained.
    CONSTRAINT ck_inspection_note CHECK (note IS NOT NULL OR (finding = 'NO_IRREGULARITY' AND coalesce(verdict, '') = 'VALID'))
);
CREATE INDEX ix_inspection_organization ON fieldwork.inspection(organization_id, recorded_at);
CREATE INDEX ix_inspection_inspector ON fieldwork.inspection(inspector_id, recorded_at);
CREATE INDEX ix_inspection_authorization ON fieldwork.inspection(authorization_id);
CREATE INDEX ix_inspection_area ON fieldwork.inspection(area_id);
CREATE INDEX ix_inspection_permit ON fieldwork.inspection(permit_id);

CREATE TABLE fieldwork.inspection_supplement (
    id uuid PRIMARY KEY,
    inspection_id uuid NOT NULL,
    kind varchar(30) NOT NULL CHECK (kind IN ('SUPPLEMENT', 'ADMINISTRATIVE_NOTE')),
    author_id uuid NOT NULL,
    text varchar(1000) NOT NULL CHECK (length(btrim(text)) > 0),
    added_at timestamptz NOT NULL,
    CONSTRAINT fk_supplement_inspection FOREIGN KEY (inspection_id) REFERENCES fieldwork.inspection(id),
    CONSTRAINT fk_supplement_author FOREIGN KEY (author_id) REFERENCES access.role_assignment(id)
);
CREATE INDEX ix_supplement_inspection ON fieldwork.inspection_supplement(inspection_id, added_at);
CREATE INDEX ix_supplement_author ON fieldwork.inspection_supplement(author_id);

CREATE FUNCTION fieldwork.check_inspection() RETURNS trigger
LANGUAGE plpgsql SECURITY DEFINER SET search_path = pg_catalog AS $$
BEGIN
    -- Saved now, not backdated, by the warden whose authorization for the area is in effect, about a permit of the
    -- warden's association checked within the last hour. The minute allows for the application clock.
    IF NEW.recorded_at < transaction_timestamp() - interval '1 minute' OR NEW.recorded_at > clock_timestamp() + interval '1 minute'
       OR (NEW.checked_at IS NOT NULL AND (NEW.checked_at > NEW.recorded_at OR NEW.checked_at < NEW.recorded_at - interval '1 hour'))
       OR NOT EXISTS (SELECT 1 FROM access.territorial_authorization t
            JOIN access.role_assignment r ON r.id = t.assignment_id
            JOIN waters.area_jurisdiction j ON j.area_id = t.area_id AND j.organization_id = r.organization_id
            WHERE t.id = NEW.authorization_id AND t.area_id = NEW.area_id AND r.role = 'WARDEN'
              AND r.user_id = NEW.inspector_id AND r.organization_id = NEW.organization_id
              AND t.valid_from <= NEW.recorded_at AND (t.valid_until IS NULL OR NEW.recorded_at < t.valid_until)
              AND (t.revoked_at IS NULL OR NEW.recorded_at < t.revoked_at)
              AND r.valid_from <= NEW.recorded_at AND (r.valid_until IS NULL OR NEW.recorded_at < r.valid_until)
              AND (r.revoked_at IS NULL OR NEW.recorded_at < r.revoked_at)
              AND j.valid_from <= NEW.recorded_at AND (j.valid_until IS NULL OR NEW.recorded_at < j.valid_until)
              AND (session_user <> 'ribolov_app' OR EXISTS (SELECT 1 FROM access.warden_context() c WHERE c.assignment_id = r.id)))
       OR (NEW.permit_id IS NOT NULL AND NOT EXISTS (SELECT 1 FROM permits.permit p
            WHERE p.id = NEW.permit_id AND p.organization_id = NEW.organization_id AND p.issued_at <= NEW.checked_at)) THEN
        RAISE EXCEPTION 'An inspection is saved by a warden now, in an area assigned to it' USING ERRCODE = '23514';
    END IF;
    RETURN NEW;
END $$;
CREATE TRIGGER check_inspection BEFORE INSERT ON fieldwork.inspection
FOR EACH ROW EXECUTE FUNCTION fieldwork.check_inspection();

CREATE FUNCTION fieldwork.check_supplement() RETURNS trigger
LANGUAGE plpgsql SECURITY DEFINER SET search_path = pg_catalog AS $$
BEGIN
    -- The warden supplements its own inspection; the administrator of the association adds a note. Both in their own
    -- name and not backdated.
    IF NEW.added_at < transaction_timestamp() - interval '1 minute' OR NEW.added_at > clock_timestamp() + interval '1 minute'
       OR NOT EXISTS (SELECT 1 FROM fieldwork.inspection i JOIN access.role_assignment r ON r.organization_id = i.organization_id
            WHERE i.id = NEW.inspection_id AND r.id = NEW.author_id AND i.recorded_at <= NEW.added_at
              AND ((NEW.kind = 'SUPPLEMENT' AND r.role = 'WARDEN' AND r.user_id = i.inspector_id)
                OR (NEW.kind = 'ADMINISTRATIVE_NOTE' AND r.role = 'ASSOCIATION_ADMIN')))
       OR (session_user = 'ribolov_app' AND NOT EXISTS (SELECT 1 FROM access.warden_context() c WHERE c.assignment_id = NEW.author_id)
            AND NOT EXISTS (SELECT 1 FROM access.operational_context() c WHERE c.assignment_id = NEW.author_id)) THEN
        RAISE EXCEPTION 'An inspection is supplemented by its warden or by the administrator of the association' USING ERRCODE = '23514';
    END IF;
    RETURN NEW;
END $$;
CREATE TRIGGER check_supplement BEFORE INSERT ON fieldwork.inspection_supplement
FOR EACH ROW EXECUTE FUNCTION fieldwork.check_supplement();

ALTER TABLE fieldwork.inspection ENABLE ROW LEVEL SECURITY;
ALTER TABLE fieldwork.inspection_supplement ENABLE ROW LEVEL SECURITY;
REVOKE UPDATE, DELETE ON fieldwork.inspection, fieldwork.inspection_supplement FROM ribolov_app;

CREATE POLICY inspection_warden_read ON fieldwork.inspection FOR SELECT TO ribolov_app
USING (EXISTS (SELECT 1 FROM access.warden_context() c
    WHERE c.user_id = inspection.inspector_id AND c.organization_id = inspection.organization_id));
CREATE POLICY inspection_admin_read ON fieldwork.inspection FOR SELECT TO ribolov_app
USING (EXISTS (SELECT 1 FROM access.operational_context() c WHERE c.role = 'ASSOCIATION_ADMIN'
    AND c.organization_id = inspection.organization_id));
CREATE POLICY inspection_warden_insert ON fieldwork.inspection FOR INSERT TO ribolov_app
WITH CHECK (EXISTS (SELECT 1 FROM access.warden_context() c
    WHERE c.user_id = inspection.inspector_id AND c.organization_id = inspection.organization_id)
    AND access.own_effective_area(area_id, organization_id));

-- A supplement is visible with its inspection, whose own policies apply inside this subquery.
CREATE POLICY supplement_read ON fieldwork.inspection_supplement FOR SELECT TO ribolov_app
USING (EXISTS (SELECT 1 FROM fieldwork.inspection i WHERE i.id = inspection_supplement.inspection_id));
CREATE POLICY supplement_warden_insert ON fieldwork.inspection_supplement FOR INSERT TO ribolov_app
WITH CHECK (kind = 'SUPPLEMENT'
    AND EXISTS (SELECT 1 FROM access.warden_context() c WHERE c.assignment_id = inspection_supplement.author_id)
    AND EXISTS (SELECT 1 FROM fieldwork.inspection i WHERE i.id = inspection_supplement.inspection_id));
CREATE POLICY supplement_admin_insert ON fieldwork.inspection_supplement FOR INSERT TO ribolov_app
WITH CHECK (kind = 'ADMINISTRATIVE_NOTE'
    AND EXISTS (SELECT 1 FROM access.operational_context() c WHERE c.role = 'ASSOCIATION_ADMIN'
        AND c.assignment_id = inspection_supplement.author_id)
    AND EXISTS (SELECT 1 FROM fieldwork.inspection i WHERE i.id = inspection_supplement.inspection_id));
