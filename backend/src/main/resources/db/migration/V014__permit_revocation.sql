-- Revocation of issued permits (DOZ-10, DOZ-11). The administrator of the issuing association revokes a permit that has
-- not ended, with a reason; the revocation takes effect when the server records it and cannot be undone. The content of
-- the permit never changes. A revoked permit no longer keeps another permit of the same product from the person.

ALTER TABLE permits.permit
    ADD COLUMN revoked_at timestamptz,
    ADD COLUMN revoked_by_id uuid,
    ADD COLUMN revocation_reason varchar(1000) CHECK (length(btrim(revocation_reason)) > 0),
    ADD CONSTRAINT fk_permit_revoker FOREIGN KEY (revoked_by_id) REFERENCES access.role_assignment(id),
    ADD CONSTRAINT ck_permit_revocation CHECK (num_nonnulls(revoked_at, revoked_by_id, revocation_reason) IN (0, 3)
        AND (revoked_at IS NULL OR (revoked_at >= issued_at AND revoked_at < ends_at)));
CREATE INDEX ix_permit_revoker ON permits.permit(revoked_by_id);

-- DOZ-09: one permit of a product for a person at a time, among the permits that were not revoked. A permit issued after
-- a revocation starts no earlier than its issue, so it never overlaps the time in which the revoked one was valid.
ALTER TABLE permits.permit DROP CONSTRAINT ex_permit_period;
ALTER TABLE permits.permit ADD CONSTRAINT ex_permit_period EXCLUDE USING gist
    (person_id WITH =, product_id WITH =, tstzrange(starts_at, ends_at, '[)') WITH &&) WHERE (revoked_at IS NULL);

CREATE OR REPLACE FUNCTION permits.check_permit() RETURNS trigger
LANGUAGE plpgsql SECURITY DEFINER SET search_path = pg_catalog AS $$
DECLARE
    request permits.permit_request%ROWTYPE;
BEGIN
    IF TG_OP = 'UPDATE' THEN
        -- The only change is revocation: once, now, before the permit ends, by the administrator of the issuer in their
        -- own name. The content stays as it was issued.
        IF OLD.revoked_at IS NOT NULL OR NEW.revoked_at IS NULL
           OR (NEW.id, NEW.number, NEW.request_id, NEW.organization_id, NEW.person_id, NEW.product_id, NEW.product_version_id,
               NEW.holder_first_name, NEW.holder_last_name, NEW.starts_at, NEW.ends_at, NEW.amount, NEW.issued_by_id, NEW.issued_at)
              IS DISTINCT FROM (OLD.id, OLD.number, OLD.request_id, OLD.organization_id, OLD.person_id, OLD.product_id,
               OLD.product_version_id, OLD.holder_first_name, OLD.holder_last_name, OLD.starts_at, OLD.ends_at, OLD.amount,
               OLD.issued_by_id, OLD.issued_at)
           OR NEW.revoked_at < transaction_timestamp() - interval '1 minute' OR NEW.revoked_at > clock_timestamp() + interval '1 minute'
           OR NOT EXISTS (SELECT 1 FROM access.role_assignment r WHERE r.id = NEW.revoked_by_id
                AND r.organization_id = OLD.organization_id AND r.role = 'ASSOCIATION_ADMIN')
           OR (session_user = 'ribolov_app' AND NOT EXISTS (SELECT 1 FROM access.operational_context() c
                WHERE c.assignment_id = NEW.revoked_by_id)) THEN
            RAISE EXCEPTION 'An issued permit only changes by being revoked once' USING ERRCODE = '42501';
        END IF;
        RETURN NEW;
    END IF;
    -- Waits for a change of the request that is in progress, and blocks one until the permit is written.
    SELECT * INTO request FROM permits.permit_request r WHERE r.id = NEW.request_id FOR UPDATE;
    -- DOZ-07 and DOZ-08: the permit of an approved request, as entered, issued now by staff of the issuer in their own
    -- name, for a person whose identity was checked and under the name the person has now. An ON_DATE permit starts at
    -- midnight of its first day, an AT_ISSUE one when it is issued. It is issued unrevoked.
    IF request.status IS DISTINCT FROM 'APPROVED' OR NEW.revoked_at IS NOT NULL
       OR (NEW.organization_id, NEW.person_id, NEW.product_version_id, NEW.ends_at, NEW.amount)
          IS DISTINCT FROM (request.organization_id, request.person_id, request.product_version_id, request.ends_at, request.amount)
       OR NEW.starts_at <> (CASE request.start_mode WHEN 'ON_DATE' THEN request.first_day::timestamp AT TIME ZONE 'Europe/Sarajevo'
                                                   ELSE NEW.issued_at END)
       OR NEW.issued_at < transaction_timestamp() - interval '1 minute' OR NEW.issued_at > clock_timestamp() + interval '1 minute'
       OR NOT EXISTS (SELECT 1 FROM permits.product_version v WHERE v.id = NEW.product_version_id AND v.product_id = NEW.product_id)
       OR NOT EXISTS (SELECT 1 FROM people.person s WHERE s.id = NEW.person_id AND s.identity_status = 'VERIFIED'
            AND s.first_name = NEW.holder_first_name AND s.last_name = NEW.holder_last_name)
       OR NOT EXISTS (SELECT 1 FROM access.role_assignment r WHERE r.id = NEW.issued_by_id
            AND r.organization_id = NEW.organization_id AND r.role IN ('ASSOCIATION_ADMIN', 'OPERATOR'))
       OR (session_user = 'ribolov_app' AND NOT EXISTS (SELECT 1 FROM access.operational_context() c
            WHERE c.assignment_id = NEW.issued_by_id))
       -- The obligation is exempted, or settled by a payment that has not been reversed.
       OR NOT EXISTS (SELECT 1 FROM billing.obligation o WHERE o.id = request.obligation_id
            AND (o.outcome = 'EXEMPTED' OR (o.outcome IS NULL AND EXISTS (SELECT 1 FROM billing.payment p
                 WHERE p.obligation_id = o.id AND p.reversed_at IS NULL))))
       -- The issuer manages every area of the coverage for the whole permit.
       OR EXISTS (SELECT 1 FROM permits.product_version_area a WHERE a.version_id = NEW.product_version_id
            AND NOT coalesce((SELECT range_agg(tstzrange(j.valid_from, j.valid_until, '[)')) FROM waters.area_jurisdiction j
                 WHERE j.area_id = a.area_id AND j.organization_id = NEW.organization_id)
                 @> tstzrange(NEW.starts_at, NEW.ends_at, '[)'), false))
       -- No full ban of the issuer applies in an area of the coverage at any moment of the permit. A ban lifted
       -- before it started never applied.
       OR EXISTS (SELECT 1 FROM rules.fishing_ban b JOIN permits.product_version_area a ON a.area_id = b.area_id
            WHERE a.version_id = NEW.product_version_id AND b.organization_id = NEW.organization_id
              AND (b.lifted_at IS NULL OR b.lifted_at > b.starts_at) AND b.starts_at < NEW.ends_at
              AND (least(b.ends_at, b.lifted_at) IS NULL OR least(b.ends_at, b.lifted_at) > NEW.starts_at))
       -- A product that requires membership needs approved memberships of the issuer, with the fee settled or
       -- exempted, for every day of the permit.
       OR EXISTS (SELECT 1 FROM permits.product_version v WHERE v.id = NEW.product_version_id AND v.membership_required
            AND NOT coalesce((SELECT range_agg(daterange(m.start_date, m.end_date, '[)')) FROM membership.membership m
                 JOIN billing.obligation o ON o.membership_id = m.id
                 WHERE m.person_id = NEW.person_id AND m.organization_id = NEW.organization_id AND m.status = 'APPROVED'
                   AND (o.outcome = 'EXEMPTED' OR (o.outcome IS NULL AND EXISTS (SELECT 1 FROM billing.payment p
                        WHERE p.obligation_id = o.id AND p.reversed_at IS NULL))))
                 @> daterange(request.first_day, (NEW.ends_at AT TIME ZONE 'Europe/Sarajevo')::date, '[)'), false)) THEN
        RAISE EXCEPTION 'The permit does not match an approved and paid request' USING ERRCODE = '23514';
    END IF;
    RETURN NEW;
END $$;

-- Revocation is the only change of a permit; nothing is deleted.
GRANT UPDATE(revoked_at, revoked_by_id, revocation_reason) ON permits.permit TO ribolov_app;

-- Only the administrator of the issuer revokes its permits, in their own name; operators read them.
CREATE POLICY permit_revoke ON permits.permit FOR UPDATE TO ribolov_app
USING (EXISTS (SELECT 1 FROM access.operational_context() c WHERE c.role = 'ASSOCIATION_ADMIN'
    AND c.organization_id = permit.organization_id))
WITH CHECK (EXISTS (SELECT 1 FROM access.operational_context() c WHERE c.role = 'ASSOCIATION_ADMIN'
    AND c.organization_id = permit.organization_id AND c.assignment_id = permit.revoked_by_id));
