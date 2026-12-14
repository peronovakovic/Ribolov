-- Permit requests and issued permits (DOZ-04 to DOZ-09). Staff of the issuing association enter a request, approve or
-- reject it, record the payment and issue the permit. The price of an approved request is an obligation in billing,
-- next to the membership fee, so that one payment register serves both.

-- Obligations are of two kinds. Every obligation names the person who owes it; only a membership fee has a membership.
ALTER TABLE billing.obligation ADD COLUMN kind varchar(20), ADD COLUMN person_id uuid;
UPDATE billing.obligation o SET kind = 'MEMBERSHIP_FEE', person_id = m.person_id FROM membership.membership m WHERE m.id = o.membership_id;
ALTER TABLE billing.obligation
    ALTER COLUMN kind SET NOT NULL,
    ALTER COLUMN person_id SET NOT NULL,
    ALTER COLUMN membership_id DROP NOT NULL,
    DROP CONSTRAINT obligation_amount_check,
    ADD CONSTRAINT ck_obligation_kind CHECK (kind IN ('MEMBERSHIP_FEE', 'PERMIT')),
    ADD CONSTRAINT ck_obligation_membership CHECK ((kind = 'MEMBERSHIP_FEE') = (membership_id IS NOT NULL)),
    -- A free permit owes nothing and is exempted from the start.
    ADD CONSTRAINT ck_obligation_amount CHECK (amount > 0 OR (amount = 0 AND kind = 'PERMIT' AND outcome = 'EXEMPTED')),
    ADD CONSTRAINT fk_obligation_person FOREIGN KEY (person_id) REFERENCES people.person(id);
CREATE INDEX ix_obligation_person ON billing.obligation(person_id);

CREATE OR REPLACE FUNCTION billing.check_obligation() RETURNS trigger
LANGUAGE plpgsql SECURITY DEFINER SET search_path = pg_catalog AS $$
BEGIN
    IF TG_OP = 'INSERT' THEN
        IF NEW.kind = 'MEMBERSHIP_FEE' THEN
            -- An obligation belongs to the association of an approved membership and keeps the amount of its price.
            -- The application opens it when the request is approved; earlier approvals are filled in by migration.
            IF NOT EXISTS (SELECT 1 FROM membership.membership m JOIN membership.membership_fee f ON f.id = m.fee_id
                    WHERE m.id = NEW.membership_id AND m.organization_id = NEW.organization_id AND m.person_id = NEW.person_id
                      AND f.amount = NEW.amount
                      AND (m.status = 'APPROVED' OR (session_user <> 'ribolov_app' AND m.status IN ('SUSPENDED', 'TERMINATED')))) THEN
                RAISE EXCEPTION 'Obligation does not match an approved membership' USING ERRCODE = '23514';
            END IF;
            IF session_user = 'ribolov_app' AND NEW.outcome IS NOT NULL THEN
                RAISE EXCEPTION 'An obligation starts without a decision' USING ERRCODE = '42501';
            END IF;
        ELSE
            -- The price of a permit request, opened by staff of the issuer in their own name for a person the association
            -- keeps. The request that it belongs to checks the amount when it is approved. A free permit starts exempted
            -- by the same staff member, on the basis the product states; a priced one starts without a decision.
            IF NOT EXISTS (SELECT 1 FROM people.person_registration g
                    WHERE g.person_id = NEW.person_id AND g.organization_id = NEW.organization_id)
               OR (NEW.amount = 0) <> (NEW.outcome IS NOT DISTINCT FROM 'EXEMPTED')
               OR (NEW.outcome IS NOT NULL AND NOT EXISTS (SELECT 1 FROM access.role_assignment r WHERE r.id = NEW.decided_by_id
                    AND r.organization_id = NEW.organization_id AND r.role IN ('ASSOCIATION_ADMIN', 'OPERATOR')))
               OR (session_user = 'ribolov_app' AND NOT EXISTS (SELECT 1 FROM access.operational_context() c
                    WHERE c.organization_id = NEW.organization_id AND c.role IN ('ASSOCIATION_ADMIN', 'OPERATOR')
                      AND (NEW.outcome IS NULL OR c.assignment_id = NEW.decided_by_id))) THEN
                RAISE EXCEPTION 'Invalid permit obligation' USING ERRCODE = '23514';
            END IF;
        END IF;
    ELSIF session_user = 'ribolov_app' THEN
        IF OLD.kind = 'PERMIT' THEN
            -- Closed once with its cancelled request, by staff in their own name, while no payment settles it.
            IF OLD.outcome IS NOT NULL OR NEW.outcome IS DISTINCT FROM 'CLOSED'
               OR NOT EXISTS (SELECT 1 FROM access.operational_context() c WHERE c.role IN ('ASSOCIATION_ADMIN', 'OPERATOR')
                    AND c.organization_id = OLD.organization_id AND c.assignment_id = NEW.decided_by_id)
               OR EXISTS (SELECT 1 FROM billing.payment p WHERE p.obligation_id = OLD.id AND p.reversed_at IS NULL) THEN
                RAISE EXCEPTION 'Invalid obligation change' USING ERRCODE = '42501';
            END IF;
        -- The administrator decides once, in their own name, while no payment settles the obligation;
        -- only members of a category that allows it are exempted.
        ELSIF OLD.outcome IS NOT NULL OR NEW.outcome IS NULL
           OR NOT EXISTS (SELECT 1 FROM access.operational_context() c WHERE c.role = 'ASSOCIATION_ADMIN'
                AND c.organization_id = OLD.organization_id AND c.assignment_id = NEW.decided_by_id)
           OR EXISTS (SELECT 1 FROM billing.payment p WHERE p.obligation_id = OLD.id AND p.reversed_at IS NULL)
           OR (NEW.outcome = 'EXEMPTED' AND NOT EXISTS (SELECT 1 FROM membership.membership m
                JOIN membership.membership_category c ON c.id = m.category_id
                WHERE m.id = OLD.membership_id AND c.exemption_allowed)) THEN
            RAISE EXCEPTION 'Invalid obligation change' USING ERRCODE = '42501';
        END IF;
    END IF;
    RETURN NEW;
END $$;

CREATE OR REPLACE FUNCTION billing.check_payment() RETURNS trigger
LANGUAGE plpgsql SECURITY DEFINER SET search_path = pg_catalog AS $$
BEGIN
    IF TG_OP = 'INSERT' THEN
        -- Waits for a decision on the obligation that is in progress, and blocks one until this payment is written.
        PERFORM 1 FROM billing.obligation o WHERE o.id = NEW.obligation_id FOR UPDATE;
        -- The full amount of an undecided obligation of the same association, recorded by its staff,
        -- for money collected no later than today.
        IF NOT EXISTS (SELECT 1 FROM billing.obligation o JOIN access.role_assignment r ON r.organization_id = o.organization_id
                WHERE o.id = NEW.obligation_id AND o.organization_id = NEW.organization_id AND o.outcome IS NULL
                  AND o.amount = NEW.amount AND r.id = NEW.recorded_by_id AND r.role IN ('ASSOCIATION_ADMIN', 'OPERATOR'))
           OR NEW.collected_on > (CURRENT_TIMESTAMP AT TIME ZONE 'Europe/Sarajevo')::date THEN
            RAISE EXCEPTION 'Payment does not match its obligation' USING ERRCODE = '23514';
        END IF;
        IF session_user = 'ribolov_app' AND NEW.reversed_at IS NOT NULL THEN
            RAISE EXCEPTION 'A payment is recorded before it is reversed' USING ERRCODE = '42501';
        END IF;
    ELSIF session_user = 'ribolov_app' THEN
        -- Only the administrator reverses a payment, once and in their own name. The payment of a permit stays until
        -- revocation of permits is in place.
        IF OLD.reversed_at IS NOT NULL OR NEW.reversed_at IS NULL
           OR NOT EXISTS (SELECT 1 FROM access.operational_context() c WHERE c.role = 'ASSOCIATION_ADMIN'
                AND c.organization_id = OLD.organization_id AND c.assignment_id = NEW.reversed_by_id)
           OR EXISTS (SELECT 1 FROM billing.obligation o WHERE o.id = OLD.obligation_id AND o.kind = 'PERMIT') THEN
            RAISE EXCEPTION 'Invalid payment change' USING ERRCODE = '42501';
        END IF;
    END IF;
    RETURN NEW;
END $$;

-- A request for a permit of one product version for one person. The period and the amount are fixed on entry: the
-- permit runs from midnight of first_day (ON_DATE) or from its issue on that day (AT_ISSUE) until ends_at.
CREATE TABLE permits.permit_request (
    id uuid PRIMARY KEY,
    version bigint NOT NULL DEFAULT 0,
    organization_id uuid NOT NULL,
    person_id uuid NOT NULL,
    product_version_id uuid NOT NULL,
    start_mode varchar(20) NOT NULL CHECK (start_mode IN ('ON_DATE', 'AT_ISSUE')),
    first_day date NOT NULL,
    ends_at timestamptz NOT NULL,
    amount numeric(10,2) NOT NULL CHECK (amount >= 0),
    status varchar(20) NOT NULL CHECK (status IN ('SUBMITTED', 'APPROVED', 'ISSUED', 'REJECTED', 'CANCELLED')),
    submitted_by_id uuid NOT NULL,
    submitted_at timestamptz NOT NULL,
    approved_by_id uuid,
    approved_at timestamptz,
    payment_due_at timestamptz,
    obligation_id uuid,
    closed_by_id uuid,
    closed_at timestamptz,
    close_reason varchar(1000) CHECK (length(btrim(close_reason)) > 0),
    CONSTRAINT fk_request_organization FOREIGN KEY (organization_id) REFERENCES organizations.organization(id),
    CONSTRAINT fk_request_person FOREIGN KEY (person_id) REFERENCES people.person(id),
    CONSTRAINT fk_request_version FOREIGN KEY (product_version_id) REFERENCES permits.product_version(id),
    CONSTRAINT fk_request_submitter FOREIGN KEY (submitted_by_id) REFERENCES access.role_assignment(id),
    CONSTRAINT fk_request_approver FOREIGN KEY (approved_by_id) REFERENCES access.role_assignment(id),
    CONSTRAINT fk_request_obligation FOREIGN KEY (obligation_id) REFERENCES billing.obligation(id),
    CONSTRAINT fk_request_closer FOREIGN KEY (closed_by_id) REFERENCES access.role_assignment(id),
    CONSTRAINT uq_request_obligation UNIQUE (obligation_id),
    CONSTRAINT ck_request_period CHECK (ends_at > first_day::timestamp AT TIME ZONE 'Europe/Sarajevo'),
    CONSTRAINT ck_request_approval CHECK (num_nonnulls(approved_by_id, approved_at, payment_due_at, obligation_id) IN (0, 4)),
    CONSTRAINT ck_request_closure CHECK (num_nonnulls(closed_by_id, closed_at, close_reason) IN (0, 3)),
    CONSTRAINT ck_request_status CHECK (
        (status = 'SUBMITTED' AND approved_at IS NULL AND closed_at IS NULL)
        OR (status IN ('APPROVED', 'ISSUED') AND approved_at IS NOT NULL AND closed_at IS NULL)
        OR (status = 'REJECTED' AND approved_at IS NULL AND closed_at IS NOT NULL)
        OR (status = 'CANCELLED' AND closed_at IS NOT NULL))
);
CREATE INDEX ix_request_organization ON permits.permit_request(organization_id, submitted_at);
CREATE INDEX ix_request_person ON permits.permit_request(person_id, first_day);
CREATE INDEX ix_request_version ON permits.permit_request(product_version_id);
CREATE INDEX ix_request_submitter ON permits.permit_request(submitted_by_id);
CREATE INDEX ix_request_approver ON permits.permit_request(approved_by_id);
CREATE INDEX ix_request_closer ON permits.permit_request(closed_by_id);

-- An issued permit. Its content never changes; the holder's name is the one at issue. Numbers are unique across all
-- issuers and are counted per calendar year in permit_number.
CREATE TABLE permits.permit (
    id uuid PRIMARY KEY,
    number varchar(20) NOT NULL CHECK (number ~ '^[0-9]{4}-[0-9]{6}$'),
    request_id uuid NOT NULL,
    organization_id uuid NOT NULL,
    person_id uuid NOT NULL,
    product_id uuid NOT NULL,
    product_version_id uuid NOT NULL,
    holder_first_name varchar(100) NOT NULL,
    holder_last_name varchar(100) NOT NULL,
    starts_at timestamptz NOT NULL,
    ends_at timestamptz NOT NULL,
    amount numeric(10,2) NOT NULL CHECK (amount >= 0),
    issued_by_id uuid NOT NULL,
    issued_at timestamptz NOT NULL,
    CONSTRAINT fk_permit_request FOREIGN KEY (request_id) REFERENCES permits.permit_request(id),
    CONSTRAINT fk_permit_organization FOREIGN KEY (organization_id) REFERENCES organizations.organization(id),
    CONSTRAINT fk_permit_person FOREIGN KEY (person_id) REFERENCES people.person(id),
    CONSTRAINT fk_permit_product FOREIGN KEY (product_id) REFERENCES permits.permit_product(id),
    CONSTRAINT fk_permit_version FOREIGN KEY (product_version_id) REFERENCES permits.product_version(id),
    CONSTRAINT fk_permit_issuer FOREIGN KEY (issued_by_id) REFERENCES access.role_assignment(id),
    CONSTRAINT uq_permit_number UNIQUE (number),
    CONSTRAINT uq_permit_request UNIQUE (request_id),
    CONSTRAINT ck_permit_period CHECK (ends_at > starts_at AND starts_at >= issued_at),
    -- DOZ-09: one permit of a product for a person at a time.
    CONSTRAINT ex_permit_period EXCLUDE USING gist
        (person_id WITH =, product_id WITH =, tstzrange(starts_at, ends_at, '[)') WITH &&)
);
CREATE INDEX ix_permit_organization ON permits.permit(organization_id, issued_at);
CREATE INDEX ix_permit_version ON permits.permit(product_version_id);
CREATE INDEX ix_permit_issuer ON permits.permit(issued_by_id);

CREATE TABLE permits.permit_number (
    calendar_year integer PRIMARY KEY CHECK (calendar_year BETWEEN 2000 AND 9999),
    last_number integer NOT NULL CHECK (last_number BETWEEN 0 AND 999999)
);

CREATE FUNCTION permits.check_request() RETURNS trigger
LANGUAGE plpgsql SECURITY DEFINER SET search_path = pg_catalog AS $$
DECLARE
    author uuid;
BEGIN
    IF TG_OP = 'INSERT' THEN
        -- Entered as submitted by staff of the issuer in their own name, for a person the association keeps, not for a
        -- past day, under the published version of a product in sale that is offered on the first day, at its price,
        -- and ending no later than that version's offer.
        IF NEW.status <> 'SUBMITTED' OR NEW.first_day < (CURRENT_TIMESTAMP AT TIME ZONE 'Europe/Sarajevo')::date
           OR NOT EXISTS (SELECT 1 FROM permits.product_version v JOIN permits.permit_product p ON p.id = v.product_id
                WHERE v.id = NEW.product_version_id AND p.organization_id = NEW.organization_id AND p.retired_at IS NULL
                  AND v.published_at IS NOT NULL AND v.price = NEW.amount AND v.valid_from <= NEW.first_day
                  AND (v.valid_until IS NULL OR NEW.ends_at <= v.valid_until::timestamp AT TIME ZONE 'Europe/Sarajevo')
                  AND NOT EXISTS (SELECT 1 FROM permits.product_version s WHERE s.product_id = v.product_id
                       AND s.published_at IS NOT NULL AND s.valid_from > v.valid_from AND s.valid_from <= NEW.first_day))
           OR NOT EXISTS (SELECT 1 FROM people.person_registration g
                WHERE g.person_id = NEW.person_id AND g.organization_id = NEW.organization_id)
           OR NOT EXISTS (SELECT 1 FROM access.role_assignment r WHERE r.id = NEW.submitted_by_id
                AND r.organization_id = NEW.organization_id AND r.role IN ('ASSOCIATION_ADMIN', 'OPERATOR'))
           OR (session_user = 'ribolov_app' AND NOT EXISTS (SELECT 1 FROM access.operational_context() c
                WHERE c.assignment_id = NEW.submitted_by_id)) THEN
            RAISE EXCEPTION 'Invalid permit request' USING ERRCODE = '23514';
        END IF;
        RETURN NEW;
    END IF;
    IF (NEW.id, NEW.organization_id, NEW.person_id, NEW.product_version_id, NEW.start_mode, NEW.first_day, NEW.ends_at,
        NEW.amount, NEW.submitted_by_id, NEW.submitted_at)
       IS DISTINCT FROM (OLD.id, OLD.organization_id, OLD.person_id, OLD.product_version_id, OLD.start_mode, OLD.first_day,
        OLD.ends_at, OLD.amount, OLD.submitted_by_id, OLD.submitted_at) THEN
        RAISE EXCEPTION 'The content of a request never changes' USING ERRCODE = '42501';
    END IF;
    IF NEW.status = OLD.status THEN
        IF (NEW.approved_by_id, NEW.approved_at, NEW.payment_due_at, NEW.obligation_id, NEW.closed_by_id, NEW.closed_at, NEW.close_reason)
           IS DISTINCT FROM (OLD.approved_by_id, OLD.approved_at, OLD.payment_due_at, OLD.obligation_id, OLD.closed_by_id,
            OLD.closed_at, OLD.close_reason) THEN
            RAISE EXCEPTION 'A request changes only with its status' USING ERRCODE = '42501';
        END IF;
        RETURN NEW;
    END IF;
    -- Every step is taken by staff of the issuer in their own name: approval by its approver, issue by the issuer of
    -- the permit, which is written first, rejection and cancellation by the one who closes the request.
    author := CASE NEW.status WHEN 'APPROVED' THEN NEW.approved_by_id
                              WHEN 'ISSUED' THEN (SELECT p.issued_by_id FROM permits.permit p WHERE p.request_id = NEW.id)
                              ELSE NEW.closed_by_id END;
    IF NOT ((OLD.status = 'SUBMITTED' AND NEW.status IN ('APPROVED', 'REJECTED', 'CANCELLED'))
            OR (OLD.status = 'APPROVED' AND NEW.status IN ('CANCELLED', 'ISSUED')))
       OR author IS NULL
       OR NOT EXISTS (SELECT 1 FROM access.role_assignment r WHERE r.id = author
            AND r.organization_id = OLD.organization_id AND r.role IN ('ASSOCIATION_ADMIN', 'OPERATOR'))
       OR (session_user = 'ribolov_app' AND NOT EXISTS (SELECT 1 FROM access.operational_context() c WHERE c.assignment_id = author))
       -- The approval is written once: with an obligation of the request's person and amount, opened for it by the
       -- issuer, for a person whose identity was checked, due no later than the permit ends.
       OR (OLD.status = 'SUBMITTED' AND NEW.status = 'APPROVED' AND (NEW.payment_due_at > OLD.ends_at
            OR NOT EXISTS (SELECT 1 FROM billing.obligation o JOIN people.person s ON s.id = o.person_id
                WHERE o.id = NEW.obligation_id AND o.kind = 'PERMIT' AND o.organization_id = OLD.organization_id
                  AND o.person_id = OLD.person_id AND o.amount = OLD.amount AND s.identity_status = 'VERIFIED'
                  AND (o.outcome IS NULL OR o.outcome = 'EXEMPTED'))))
       OR (OLD.status = 'APPROVED' AND (NEW.approved_by_id, NEW.approved_at, NEW.payment_due_at, NEW.obligation_id)
            IS DISTINCT FROM (OLD.approved_by_id, OLD.approved_at, OLD.payment_due_at, OLD.obligation_id))
       -- An approved request is cancelled only together with its obligation, which closes only while unpaid.
       OR (OLD.status = 'APPROVED' AND NEW.status = 'CANCELLED' AND NOT EXISTS (SELECT 1 FROM billing.obligation o
            WHERE o.id = OLD.obligation_id AND o.outcome = 'CLOSED')) THEN
        RAISE EXCEPTION 'Invalid permit request change' USING ERRCODE = '42501';
    END IF;
    RETURN NEW;
END $$;
CREATE TRIGGER check_request BEFORE INSERT OR UPDATE ON permits.permit_request
FOR EACH ROW EXECUTE FUNCTION permits.check_request();

CREATE FUNCTION permits.check_permit() RETURNS trigger
LANGUAGE plpgsql SECURITY DEFINER SET search_path = pg_catalog AS $$
DECLARE
    request permits.permit_request%ROWTYPE;
BEGIN
    IF TG_OP = 'UPDATE' THEN
        RAISE EXCEPTION 'An issued permit never changes' USING ERRCODE = '42501';
    END IF;
    -- Waits for a change of the request that is in progress, and blocks one until the permit is written.
    SELECT * INTO request FROM permits.permit_request r WHERE r.id = NEW.request_id FOR UPDATE;
    -- DOZ-07 and DOZ-08: the permit of an approved request, as entered, issued now by staff of the issuer in their own
    -- name, for a person whose identity was checked and under the name the person has now. An ON_DATE permit starts at
    -- midnight of its first day, an AT_ISSUE one when it is issued.
    IF request.status IS DISTINCT FROM 'APPROVED'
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
CREATE TRIGGER check_permit BEFORE INSERT OR UPDATE ON permits.permit
FOR EACH ROW EXECUTE FUNCTION permits.check_permit();

CREATE FUNCTION permits.check_permit_number() RETURNS trigger
LANGUAGE plpgsql SECURITY DEFINER SET search_path = pg_catalog AS $$
BEGIN
    -- The numbers of a year start from zero and grow by one with every permit; none is given out twice.
    IF (TG_OP = 'INSERT' AND NEW.last_number <> 0)
       OR (TG_OP = 'UPDATE' AND (NEW.calendar_year <> OLD.calendar_year OR NEW.last_number <> OLD.last_number + 1)) THEN
        RAISE EXCEPTION 'Permit numbers only grow by one' USING ERRCODE = '42501';
    END IF;
    RETURN NEW;
END $$;
CREATE TRIGGER check_permit_number BEFORE INSERT OR UPDATE ON permits.permit_number
FOR EACH ROW EXECUTE FUNCTION permits.check_permit_number();

ALTER TABLE permits.permit_request ENABLE ROW LEVEL SECURITY;
ALTER TABLE permits.permit ENABLE ROW LEVEL SECURITY;
ALTER TABLE permits.permit_number ENABLE ROW LEVEL SECURITY;

-- Nothing is deleted. A request changes its status and the data of that step; a permit never changes.
REVOKE UPDATE, DELETE ON permits.permit_request, permits.permit, permits.permit_number FROM ribolov_app;
GRANT UPDATE(status, approved_by_id, approved_at, payment_due_at, obligation_id, closed_by_id, closed_at, close_reason, version)
    ON permits.permit_request TO ribolov_app;
GRANT UPDATE(last_number) ON permits.permit_number TO ribolov_app;

-- Staff of the issuer read its requests and permits, enter requests and issue permits in their own name.
CREATE POLICY request_read ON permits.permit_request FOR SELECT TO ribolov_app
USING (EXISTS (SELECT 1 FROM access.operational_context() c WHERE c.role IN ('ASSOCIATION_ADMIN', 'OPERATOR')
    AND c.organization_id = permit_request.organization_id));
CREATE POLICY request_insert ON permits.permit_request FOR INSERT TO ribolov_app
WITH CHECK (EXISTS (SELECT 1 FROM access.operational_context() c WHERE c.role IN ('ASSOCIATION_ADMIN', 'OPERATOR')
    AND c.organization_id = permit_request.organization_id AND c.assignment_id = permit_request.submitted_by_id));
CREATE POLICY request_update ON permits.permit_request FOR UPDATE TO ribolov_app
USING (EXISTS (SELECT 1 FROM access.operational_context() c WHERE c.role IN ('ASSOCIATION_ADMIN', 'OPERATOR')
    AND c.organization_id = permit_request.organization_id))
WITH CHECK (EXISTS (SELECT 1 FROM access.operational_context() c WHERE c.role IN ('ASSOCIATION_ADMIN', 'OPERATOR')
    AND c.organization_id = permit_request.organization_id));

CREATE POLICY permit_read ON permits.permit FOR SELECT TO ribolov_app
USING (EXISTS (SELECT 1 FROM access.operational_context() c WHERE c.role IN ('ASSOCIATION_ADMIN', 'OPERATOR')
    AND c.organization_id = permit.organization_id));
CREATE POLICY permit_insert ON permits.permit FOR INSERT TO ribolov_app
WITH CHECK (EXISTS (SELECT 1 FROM access.operational_context() c WHERE c.role IN ('ASSOCIATION_ADMIN', 'OPERATOR')
    AND c.organization_id = permit.organization_id AND c.assignment_id = permit.issued_by_id));

-- The counter is shared by all issuers; association staff take the next number when they issue a permit.
CREATE POLICY number_staff ON permits.permit_number FOR ALL TO ribolov_app
USING (EXISTS (SELECT 1 FROM access.operational_context() c WHERE c.role IN ('ASSOCIATION_ADMIN', 'OPERATOR')))
WITH CHECK (EXISTS (SELECT 1 FROM access.operational_context() c WHERE c.role IN ('ASSOCIATION_ADMIN', 'OPERATOR')));
