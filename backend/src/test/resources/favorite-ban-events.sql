-- H2 has neither PostgreSQL's row policies nor LATERAL. The inbox query supplies the active account.
CREATE OR REPLACE VIEW notifications.favorite_ban_event AS
SELECT f.account_id, e.ban_id, e.area_id, o.name AS organization_name, g.title, e.kind, e.occurred_at
FROM site.favorite_water f
JOIN people.person_account a ON a.id = f.account_id
JOIN waters.area_jurisdiction j ON j.area_id = f.area_id
JOIN waters.area_guide g ON g.jurisdiction_id = j.id
JOIN organizations.organization o ON o.id = j.organization_id
JOIN (
    SELECT id AS ban_id, area_id, organization_id, 'BAN_PUBLISHED' AS kind, created_at AS occurred_at
    FROM rules.fishing_ban
    UNION ALL
    SELECT id, area_id, organization_id, CASE WHEN lifted_at <= starts_at THEN 'BAN_WITHDRAWN' ELSE 'BAN_LIFTED' END, lifted_at
    FROM rules.fishing_ban WHERE lifted_at IS NOT NULL
) e ON e.area_id = f.area_id AND e.organization_id = j.organization_id
WHERE a.ended_at IS NULL AND g.published AND o.status = 'ACTIVE' AND o.type = 'ASSOCIATION'
  AND j.valid_from <= CURRENT_TIMESTAMP AND (j.valid_until IS NULL OR j.valid_until > CURRENT_TIMESTAMP)
  AND e.occurred_at >= greatest(f.saved_at, a.linked_at);
