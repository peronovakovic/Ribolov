-- A personal notebook stays with this account link. It is never part of the public post feed.
CREATE SCHEMA journal;
GRANT USAGE ON SCHEMA journal TO ribolov_app;

CREATE TABLE journal.catch_entry (
    id uuid PRIMARY KEY,
    account_id uuid NOT NULL REFERENCES people.person_account(id),
    version bigint NOT NULL DEFAULT 0,
    caught_on date NOT NULL,
    species varchar(80) NOT NULL CHECK (btrim(species) <> ''),
    spot varchar(160) NOT NULL CHECK (btrim(spot) <> ''),
    latitude double precision CHECK (latitude BETWEEN -90 AND 90),
    longitude double precision CHECK (longitude BETWEEN -180 AND 180),
    weight_kg numeric(7,3) CHECK (weight_kg > 0),
    length_cm numeric(5,1) CHECK (length_cm > 0),
    released boolean NOT NULL,
    note varchar(1000),
    created_at timestamptz NOT NULL,
    updated_at timestamptz NOT NULL,
    CHECK ((latitude IS NULL) = (longitude IS NULL)),
    CHECK (caught_on <= (updated_at AT TIME ZONE 'Europe/Sarajevo')::date)
);
CREATE INDEX catch_history ON journal.catch_entry(account_id, caught_on DESC, created_at DESC, id);
CREATE TABLE journal.catch_photo (
    id uuid PRIMARY KEY,
    entry_id uuid NOT NULL REFERENCES journal.catch_entry(id) ON DELETE CASCADE,
    position_no integer NOT NULL CHECK (position_no BETWEEN 1 AND 3),
    content bytea NOT NULL CHECK (octet_length(content) BETWEEN 1 AND 1048576),
    UNIQUE (entry_id, position_no)
);

GRANT SELECT, INSERT, DELETE ON journal.catch_entry, journal.catch_photo TO ribolov_app;
GRANT UPDATE (version,caught_on,species,spot,latitude,longitude,weight_kg,length_cm,released,note,updated_at)
    ON journal.catch_entry TO ribolov_app;

ALTER TABLE journal.catch_entry ENABLE ROW LEVEL SECURITY;
ALTER TABLE journal.catch_photo ENABLE ROW LEVEL SECURITY;
-- FOR ALL uses the same condition for WITH CHECK. An ended link cannot be used through a new account.
CREATE POLICY own_catches ON journal.catch_entry TO ribolov_app USING (
    EXISTS (SELECT 1 FROM people.person_account a WHERE a.id = account_id
        AND a.ended_at IS NULL AND a.person_id = people.angler_person())
);
CREATE POLICY own_photos ON journal.catch_photo TO ribolov_app USING (
    EXISTS (SELECT 1 FROM journal.catch_entry e WHERE e.id = entry_id)
);
