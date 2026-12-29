-- No existing or newly entered catch participates by default.
ALTER TABLE journal.catch_entry ADD COLUMN ranked boolean NOT NULL DEFAULT false;
ALTER TABLE journal.catch_entry ADD CONSTRAINT ranked_catch_measured
    CHECK (NOT ranked OR weight_kg IS NOT NULL OR length_cm IS NOT NULL);
GRANT UPDATE (ranked) ON journal.catch_entry TO ribolov_app;
CREATE INDEX ranked_catch_month ON journal.catch_entry (caught_on, account_id) WHERE ranked;

-- The owner of this read-only projection can read the underlying tables. Runtime users do not
-- gain a policy on anyone else's private journal. No keys, exact days, locations, notes or media.
CREATE VIEW journal.catch_ranking WITH (security_barrier = true) AS
    SELECT u.display_name AS angler_name, e.species, to_char(e.caught_on, 'YYYY-MM') AS catch_month,
           e.weight_kg, e.length_cm,
           (u.issuer = current_setting('ribolov.issuer', true)
            AND u.subject = current_setting('ribolov.subject', true)) AS own
    FROM journal.catch_entry e
    JOIN people.person_account a ON a.id = e.account_id AND a.ended_at IS NULL
    JOIN access.application_user u ON u.id = a.user_id AND u.active
    WHERE access.site_reader() AND e.ranked AND EXISTS (
        SELECT 1 FROM access.role_assignment r
        WHERE r.user_id = u.id AND r.role = 'ANGLER' AND r.organization_id IS NULL
          AND r.valid_from <= CURRENT_TIMESTAMP
          AND (r.valid_until IS NULL OR r.valid_until > CURRENT_TIMESTAMP)
          AND (r.revoked_at IS NULL OR r.revoked_at > CURRENT_TIMESTAMP)
    );
REVOKE ALL ON journal.catch_ranking FROM PUBLIC, ribolov_app;
GRANT SELECT ON journal.catch_ranking TO ribolov_app;
