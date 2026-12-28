-- The angler only sees the two public changes to a ban, never the author or the internal reason for lifting it.
-- Project from the current subscription and guide so removing a favorite or withdrawing a guide takes effect at once.
CREATE VIEW notifications.favorite_ban_event WITH (security_barrier = true) AS
SELECT f.account_id, b.id AS ban_id, b.area_id, o.name AS organization_name, g.title, e.kind, e.occurred_at
FROM site.favorite_water f
JOIN people.person_account a ON a.id = f.account_id
JOIN waters.area_jurisdiction j ON j.area_id = f.area_id
JOIN waters.area_guide g ON g.jurisdiction_id = j.id
JOIN organizations.organization o ON o.id = j.organization_id
JOIN rules.fishing_ban b ON b.area_id = f.area_id AND b.organization_id = j.organization_id
CROSS JOIN LATERAL (VALUES
    ('BAN_PUBLISHED', b.created_at),
    (CASE WHEN b.lifted_at <= b.starts_at THEN 'BAN_WITHDRAWN' ELSE 'BAN_LIFTED' END, b.lifted_at)
) AS e(kind, occurred_at)
WHERE a.ended_at IS NULL AND a.person_id = (SELECT people.angler_person())
  AND g.published AND o.status = 'ACTIVE' AND o.type = 'ASSOCIATION'
  AND j.valid_from <= CURRENT_TIMESTAMP AND (j.valid_until IS NULL OR j.valid_until > CURRENT_TIMESTAMP)
  AND e.occurred_at >= greatest(f.saved_at, a.linked_at) AND e.occurred_at <= CURRENT_TIMESTAMP;

REVOKE ALL ON notifications.favorite_ban_event FROM PUBLIC, ribolov_app;
GRANT SELECT ON notifications.favorite_ban_event TO ribolov_app;

-- The source of a receipt is the ban, not the removable favorite. Publication and lifting are distinct events.
ALTER TABLE notifications.notification_read
    ADD COLUMN ban_id uuid REFERENCES rules.fishing_ban(id),
    DROP CONSTRAINT ck_notification_source;
ALTER TABLE notifications.notification_read ADD CONSTRAINT ck_notification_source CHECK (
    num_nonnulls(membership_id, request_id, permit_id, payment_id, ban_id) = 1 AND (
        (membership_id IS NOT NULL AND kind IN ('MEMBERSHIP_APPROVED','MEMBERSHIP_REJECTED')) OR
        (request_id IS NOT NULL AND kind IN ('REQUEST_APPROVED','REQUEST_REJECTED','REQUEST_EXPIRED')) OR
        (permit_id IS NOT NULL AND kind IN ('PERMIT_ISSUED','PERMIT_EXPIRED','PERMIT_REVOKED')) OR
        (payment_id IS NOT NULL AND kind IN ('MEMBERSHIP_PAID','PERMIT_PAID')) OR
        (ban_id IS NOT NULL AND kind IN ('BAN_PUBLISHED','BAN_LIFTED','BAN_WITHDRAWN'))
    ));
CREATE UNIQUE INDEX uq_ban_read ON notifications.notification_read(account_id, kind, ban_id) WHERE ban_id IS NOT NULL;

CREATE POLICY insert_own_ban_receipt ON notifications.notification_read FOR INSERT TO ribolov_app
WITH CHECK (ban_id IS NOT NULL AND EXISTS (
    SELECT 1 FROM notifications.favorite_ban_event e
    WHERE e.account_id = notification_read.account_id AND e.ban_id = notification_read.ban_id
      AND e.kind = notification_read.kind
));
