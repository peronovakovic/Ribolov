-- Association notices are tied to a single period of jurisdiction. Corrections are withdrawn and republished.
CREATE TABLE waters.area_event (
    id uuid PRIMARY KEY,
    version bigint NOT NULL DEFAULT 0,
    jurisdiction_id uuid NOT NULL REFERENCES waters.area_jurisdiction(id),
    kind varchar(20) NOT NULL CHECK (kind IN ('CLOSED_SEASON','SEASON_OPENING','COMPETITION')),
    title varchar(160) NOT NULL CHECK (btrim(title) <> ''),
    first_day date NOT NULL,
    last_day date NOT NULL,
    starts_at timestamptz,
    details varchar(1000),
    withdrawn boolean NOT NULL DEFAULT false,
    CHECK (first_day <= last_day AND (kind = 'CLOSED_SEASON' OR first_day = last_day)),
    CHECK ((kind = 'COMPETITION') = (starts_at IS NOT NULL)),
    CHECK ((starts_at AT TIME ZONE 'Europe/Sarajevo')::date = first_day)
);
CREATE INDEX area_event_upcoming ON waters.area_event (jurisdiction_id, last_day, first_day) WHERE NOT withdrawn;
ALTER TABLE waters.area_event ENABLE ROW LEVEL SECURITY;
REVOKE ALL ON waters.area_event FROM PUBLIC, ribolov_app;
GRANT SELECT, INSERT, UPDATE(version, withdrawn) ON waters.area_event TO ribolov_app;

CREATE POLICY event_admin_read ON waters.area_event FOR SELECT TO ribolov_app
    USING (waters.guide_editor(jurisdiction_id));
CREATE POLICY event_publish ON waters.area_event FOR INSERT TO ribolov_app
    WITH CHECK (waters.guide_editor(jurisdiction_id) AND access.admin_is_fresh() AND NOT withdrawn
        AND last_day >= (CURRENT_TIMESTAMP AT TIME ZONE 'Europe/Sarajevo')::date
        AND (starts_at IS NULL OR starts_at > CURRENT_TIMESTAMP)
        AND EXISTS (SELECT 1 FROM waters.area_jurisdiction j WHERE j.id = jurisdiction_id
            AND first_day >= (j.valid_from AT TIME ZONE 'Europe/Sarajevo')::date
            AND (j.valid_until IS NULL OR (last_day + 1)::timestamp AT TIME ZONE 'Europe/Sarajevo' <= j.valid_until)));
CREATE POLICY event_withdraw ON waters.area_event FOR UPDATE TO ribolov_app
    USING (waters.guide_editor(jurisdiction_id) AND access.admin_is_fresh() AND NOT withdrawn)
    WITH CHECK (waters.guide_editor(jurisdiction_id) AND access.admin_is_fresh() AND withdrawn);

CREATE POLICY event_site_read ON waters.area_event FOR SELECT TO ribolov_app
    USING (access.site_reader() AND NOT withdrawn
        AND last_day >= (CURRENT_TIMESTAMP AT TIME ZONE 'Europe/Sarajevo')::date
        AND EXISTS (SELECT 1 FROM waters.area_jurisdiction j WHERE j.id = jurisdiction_id
            AND organizations.site_association(j.organization_id) AND j.valid_from <= CURRENT_TIMESTAMP
            AND (j.valid_until IS NULL OR (j.valid_until > CURRENT_TIMESTAMP
                AND first_day::timestamp AT TIME ZONE 'Europe/Sarajevo' < j.valid_until
                AND (starts_at IS NULL OR starts_at < j.valid_until)))));
