-- A private preference follows the area across guide updates, and stays with the original account link.
CREATE SCHEMA site;
GRANT USAGE ON SCHEMA site TO ribolov_app;

CREATE TABLE site.favorite_water (
    id uuid PRIMARY KEY,
    account_id uuid NOT NULL REFERENCES people.person_account(id),
    area_id uuid NOT NULL REFERENCES waters.fishing_area(id),
    saved_at timestamptz NOT NULL,
    UNIQUE (account_id, area_id)
);
ALTER TABLE site.favorite_water ENABLE ROW LEVEL SECURITY;
GRANT SELECT, INSERT, DELETE ON site.favorite_water TO ribolov_app;

-- Withdrawal of a public guide prevents new saves, but never traps an existing preference.
CREATE POLICY own_favorites ON site.favorite_water TO ribolov_app
    USING (EXISTS (SELECT 1 FROM people.person_account a WHERE a.id = account_id
        AND a.ended_at IS NULL AND a.person_id = people.angler_person()))
    WITH CHECK (waters.listed(area_id, NULL) AND EXISTS (SELECT 1 FROM people.person_account a
        WHERE a.id = account_id AND a.ended_at IS NULL AND a.person_id = people.angler_person()));
