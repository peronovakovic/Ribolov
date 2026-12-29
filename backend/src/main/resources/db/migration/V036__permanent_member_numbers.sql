-- CLA-04. One registration per person and association already exists, even across seasons.
-- The public number comes from a single sequence. It is independent of all internal UUIDs.
CREATE TABLE membership.association_member (
    id uuid PRIMARY KEY,
    registration_id uuid NOT NULL UNIQUE,
    member_number bigint GENERATED ALWAYS AS IDENTITY UNIQUE,
    CONSTRAINT fk_association_member_registration FOREIGN KEY (registration_id) REFERENCES people.person_registration(id)
);

-- Previously approved members keep their number even if their last season has ended.
INSERT INTO membership.association_member(id, registration_id)
SELECT gen_random_uuid(), g.id
FROM people.person_registration g
JOIN membership.membership m ON m.person_id = g.person_id AND m.organization_id = g.organization_id
WHERE m.status IN ('APPROVED', 'SUSPENDED', 'TERMINATED')
GROUP BY g.id
ORDER BY min(m.requested_at), g.id;

ALTER TABLE membership.association_member ENABLE ROW LEVEL SECURITY;
REVOKE INSERT, UPDATE, DELETE ON membership.association_member FROM ribolov_app;
REVOKE ALL ON SEQUENCE membership.association_member_member_number_seq FROM ribolov_app;
GRANT INSERT(id, registration_id) ON membership.association_member TO ribolov_app;

CREATE POLICY association_member_read ON membership.association_member FOR SELECT TO ribolov_app
USING (EXISTS (SELECT 1 FROM people.person_registration g WHERE g.id = association_member.registration_id
    AND (g.person_id = people.angler_person() OR EXISTS (SELECT 1 FROM access.operational_context() c
        WHERE c.organization_id = g.organization_id AND c.role IN ('ASSOCIATION_ADMIN', 'OPERATOR')))));

-- Only the staff approving the membership may allocate a number. The database supplies its value.
CREATE POLICY association_member_insert ON membership.association_member FOR INSERT TO ribolov_app
WITH CHECK (EXISTS (SELECT 1 FROM people.person_registration g
    JOIN membership.membership m ON m.person_id = g.person_id AND m.organization_id = g.organization_id
    JOIN access.operational_context() c ON c.organization_id = g.organization_id
    WHERE g.id = association_member.registration_id AND m.status = 'APPROVED'
      AND c.role IN ('ASSOCIATION_ADMIN', 'OPERATOR')));
