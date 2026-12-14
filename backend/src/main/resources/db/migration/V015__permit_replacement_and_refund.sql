-- Administrative replacement of a permit (DOZ-12, KP-17) and the full refund of a permit payment (UPL-07, KP-18, ODL-14).
-- A replacement revokes the permit and issues a new one on the same request and payment in one step. A refund is
-- requested, approved together with the revocation of the permit in force, rejected, or executed; an executed refund
-- closes the obligation, and a request without a permit is then closed without issue (DOZ-05, KP-44).

-- PODACI-02: a request keeps every document of its chain of replacements, of which at most one is not revoked. A
-- replacement names the permit it replaces, and a permit is replaced at most once.
ALTER TABLE permits.permit
    DROP CONSTRAINT uq_permit_request,
    ADD COLUMN replaces_id uuid,
    ADD CONSTRAINT fk_permit_replaces FOREIGN KEY (replaces_id) REFERENCES permits.permit(id),
    ADD CONSTRAINT uq_permit_replaces UNIQUE (replaces_id);
CREATE INDEX ix_permit_request ON permits.permit(request_id);
CREATE UNIQUE INDEX uq_permit_request_active ON permits.permit(request_id) WHERE revoked_at IS NULL;

-- DOZ-05: a paid request without a permit ends as closed without issue once its money is returned.
ALTER TABLE permits.permit_request
    DROP CONSTRAINT permit_request_status_check,
    DROP CONSTRAINT ck_request_status,
    ADD CONSTRAINT permit_request_status_check
        CHECK (status IN ('SUBMITTED', 'APPROVED', 'ISSUED', 'REJECTED', 'CANCELLED', 'CLOSED_WITHOUT_ISSUE')),
    ADD CONSTRAINT ck_request_status CHECK (
        (status = 'SUBMITTED' AND approved_at IS NULL AND closed_at IS NULL)
        OR (status IN ('APPROVED', 'ISSUED') AND approved_at IS NOT NULL AND closed_at IS NULL)
        OR (status = 'REJECTED' AND approved_at IS NULL AND closed_at IS NOT NULL)
        OR (status = 'CANCELLED' AND closed_at IS NOT NULL)
        OR (status = 'CLOSED_WITHOUT_ISSUE' AND approved_at IS NOT NULL AND closed_at IS NOT NULL));

-- UPL-07: the full refund of one payment. The system moves no money: the administrator records the request, the
-- decision and the payout that was made, with its date and the reference of the outgoing transfer or cash voucher.
CREATE TABLE billing.refund (
    id uuid PRIMARY KEY,
    version bigint NOT NULL DEFAULT 0,
    organization_id uuid NOT NULL,
    payment_id uuid NOT NULL,
    amount numeric(10,2) NOT NULL CHECK (amount > 0),
    status varchar(20) NOT NULL CHECK (status IN ('REQUESTED', 'APPROVED', 'EXECUTED', 'REJECTED')),
    reason varchar(1000) NOT NULL CHECK (length(btrim(reason)) > 0),
    requested_by_id uuid NOT NULL,
    requested_at timestamptz NOT NULL,
    decided_by_id uuid,
    decided_at timestamptz,
    rejection_reason varchar(1000) CHECK (length(btrim(rejection_reason)) > 0),
    method varchar(20) CHECK (method IN ('CASH', 'BANK_TRANSFER')),
    paid_on date,
    reference varchar(100) CHECK (length(btrim(reference)) > 0),
    executed_by_id uuid,
    executed_at timestamptz,
    CONSTRAINT fk_refund_organization FOREIGN KEY (organization_id) REFERENCES organizations.organization(id),
    CONSTRAINT fk_refund_payment FOREIGN KEY (payment_id) REFERENCES billing.payment(id),
    CONSTRAINT fk_refund_requester FOREIGN KEY (requested_by_id) REFERENCES access.role_assignment(id),
    CONSTRAINT fk_refund_decider FOREIGN KEY (decided_by_id) REFERENCES access.role_assignment(id),
    CONSTRAINT fk_refund_executor FOREIGN KEY (executed_by_id) REFERENCES access.role_assignment(id),
    CONSTRAINT ck_refund_decision CHECK (num_nonnulls(decided_by_id, decided_at) IN (0, 2)),
    CONSTRAINT ck_refund_execution CHECK (num_nonnulls(method, paid_on, reference, executed_by_id, executed_at) IN (0, 5)),
    CONSTRAINT ck_refund_status CHECK (
        (status = 'REQUESTED' AND decided_at IS NULL AND rejection_reason IS NULL AND executed_at IS NULL)
        OR (status = 'APPROVED' AND decided_at IS NOT NULL AND rejection_reason IS NULL AND executed_at IS NULL)
        OR (status = 'EXECUTED' AND decided_at IS NOT NULL AND rejection_reason IS NULL AND executed_at IS NOT NULL)
        OR (status = 'REJECTED' AND decided_at IS NOT NULL AND rejection_reason IS NOT NULL AND executed_at IS NULL)),
    CONSTRAINT ck_refund_order CHECK (decided_at >= requested_at AND executed_at >= decided_at)
);
CREATE INDEX ix_refund_organization ON billing.refund(organization_id, requested_at);
CREATE INDEX ix_refund_payment ON billing.refund(payment_id);
CREATE INDEX ix_refund_requester ON billing.refund(requested_by_id);
CREATE INDEX ix_refund_decider ON billing.refund(decided_by_id);
CREATE INDEX ix_refund_executor ON billing.refund(executed_by_id);
-- KP-18: one refund of a payment at a time, so that its money is never returned twice; a rejected one may be followed
-- by another. The reference of a payout is unique like the reference of a payment.
CREATE UNIQUE INDEX uq_refund_payment ON billing.refund(payment_id) WHERE status <> 'REJECTED';
CREATE UNIQUE INDEX uq_refund_bank_reference ON billing.refund(organization_id, upper(reference)) WHERE method = 'BANK_TRANSFER';
CREATE UNIQUE INDEX uq_refund_cash_voucher ON billing.refund(organization_id, (extract(year FROM paid_on)), upper(reference))
    WHERE method = 'CASH';

CREATE FUNCTION billing.check_refund() RETURNS trigger
LANGUAGE plpgsql SECURITY DEFINER SET search_path = pg_catalog AS $$
DECLARE
    paid billing.payment%ROWTYPE;
    author uuid;
BEGIN
    -- Waits for a reversal or another refund of the payment that is in progress, and blocks one until this is written.
    SELECT * INTO paid FROM billing.payment p WHERE p.id = NEW.payment_id FOR UPDATE;
    IF TG_OP = 'INSERT' THEN
        -- Requested now by the administrator in their own name, for the full amount of a payment that is not reversed and
        -- still settles the obligation of a permit.
        IF NEW.status <> 'REQUESTED' OR paid.id IS NULL OR paid.reversed_at IS NOT NULL
           OR NEW.organization_id IS DISTINCT FROM paid.organization_id OR NEW.amount <> paid.amount
           OR NEW.requested_at < transaction_timestamp() - interval '1 minute' OR NEW.requested_at > clock_timestamp() + interval '1 minute'
           OR NOT EXISTS (SELECT 1 FROM billing.obligation o WHERE o.id = paid.obligation_id AND o.kind = 'PERMIT' AND o.outcome IS NULL)
           OR NOT EXISTS (SELECT 1 FROM access.role_assignment r WHERE r.id = NEW.requested_by_id
                AND r.organization_id = NEW.organization_id AND r.role = 'ASSOCIATION_ADMIN')
           OR (session_user = 'ribolov_app' AND NOT EXISTS (SELECT 1 FROM access.operational_context() c
                WHERE c.assignment_id = NEW.requested_by_id)) THEN
            RAISE EXCEPTION 'Invalid refund' USING ERRCODE = '23514';
        END IF;
        RETURN NEW;
    END IF;
    IF (NEW.id, NEW.organization_id, NEW.payment_id, NEW.amount, NEW.reason, NEW.requested_by_id, NEW.requested_at)
       IS DISTINCT FROM (OLD.id, OLD.organization_id, OLD.payment_id, OLD.amount, OLD.reason, OLD.requested_by_id, OLD.requested_at) THEN
        RAISE EXCEPTION 'The request for a refund never changes' USING ERRCODE = '42501';
    END IF;
    IF NEW.status = OLD.status THEN
        IF (NEW.decided_by_id, NEW.decided_at, NEW.rejection_reason, NEW.method, NEW.paid_on, NEW.reference, NEW.executed_by_id, NEW.executed_at)
           IS DISTINCT FROM (OLD.decided_by_id, OLD.decided_at, OLD.rejection_reason, OLD.method, OLD.paid_on, OLD.reference,
            OLD.executed_by_id, OLD.executed_at) THEN
            RAISE EXCEPTION 'A refund changes only with its status' USING ERRCODE = '42501';
        END IF;
        RETURN NEW;
    END IF;
    -- Every step is taken now by the administrator in their own name: approval and rejection by the one who decides,
    -- execution by the one who records the payout, which keeps the decision.
    author := CASE NEW.status WHEN 'EXECUTED' THEN NEW.executed_by_id ELSE NEW.decided_by_id END;
    IF NOT ((OLD.status = 'REQUESTED' AND NEW.status IN ('APPROVED', 'REJECTED')) OR (OLD.status = 'APPROVED' AND NEW.status = 'EXECUTED'))
       OR NOT EXISTS (SELECT 1 FROM access.role_assignment r WHERE r.id = author
            AND r.organization_id = OLD.organization_id AND r.role = 'ASSOCIATION_ADMIN')
       OR (session_user = 'ribolov_app' AND NOT EXISTS (SELECT 1 FROM access.operational_context() c WHERE c.assignment_id = author))
       OR (NEW.status <> 'EXECUTED' AND (NEW.decided_at < transaction_timestamp() - interval '1 minute'
            OR NEW.decided_at > clock_timestamp() + interval '1 minute'))
       OR (NEW.status = 'EXECUTED' AND ((NEW.decided_by_id, NEW.decided_at) IS DISTINCT FROM (OLD.decided_by_id, OLD.decided_at)
            OR NEW.executed_at < transaction_timestamp() - interval '1 minute' OR NEW.executed_at > clock_timestamp() + interval '1 minute'
            OR NEW.paid_on > (CURRENT_TIMESTAMP AT TIME ZONE 'Europe/Sarajevo')::date OR NEW.paid_on < paid.collected_on))
       -- The money is returned while the payment still settles the obligation.
       OR (NEW.status <> 'REJECTED' AND (paid.reversed_at IS NOT NULL
            OR NOT EXISTS (SELECT 1 FROM billing.obligation o WHERE o.id = paid.obligation_id AND o.outcome IS NULL)))
       -- UPL-07 and ODL-14: approved only once no document of the request that the payment settles is in force: every
       -- permit of its chain of replacements is revoked.
       OR (NEW.status = 'APPROVED' AND EXISTS (SELECT 1 FROM permits.permit d JOIN permits.permit_request q ON q.id = d.request_id
            WHERE q.obligation_id = paid.obligation_id AND d.revoked_at IS NULL)) THEN
        RAISE EXCEPTION 'Invalid refund change' USING ERRCODE = '42501';
    END IF;
    RETURN NEW;
END $$;
CREATE TRIGGER check_refund BEFORE INSERT OR UPDATE ON billing.refund
FOR EACH ROW EXECUTE FUNCTION billing.check_refund();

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
            -- Closed once, by staff in their own name: with its cancelled request while no payment settles it, or by the
            -- administrator once the full refund of its payment is executed (UPL-07).
            IF OLD.outcome IS NOT NULL OR NEW.outcome IS DISTINCT FROM 'CLOSED'
               OR NOT EXISTS (SELECT 1 FROM access.operational_context() c WHERE c.role IN ('ASSOCIATION_ADMIN', 'OPERATOR')
                    AND c.organization_id = OLD.organization_id AND c.assignment_id = NEW.decided_by_id)
               OR EXISTS (SELECT 1 FROM billing.payment p WHERE p.obligation_id = OLD.id AND p.reversed_at IS NULL
                    AND NOT EXISTS (SELECT 1 FROM billing.refund f WHERE f.payment_id = p.id AND f.status = 'EXECUTED'))
               OR (EXISTS (SELECT 1 FROM billing.payment p WHERE p.obligation_id = OLD.id AND p.reversed_at IS NULL)
                   AND NOT EXISTS (SELECT 1 FROM access.operational_context() c WHERE c.role = 'ASSOCIATION_ADMIN'
                        AND c.assignment_id = NEW.decided_by_id)) THEN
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
        -- Only the administrator reverses a payment, once and in their own name. The payment of a permit is not reversed,
        -- and neither is a payment whose money is being or has been returned (UPL-07, KP-18).
        IF OLD.reversed_at IS NOT NULL OR NEW.reversed_at IS NULL
           OR NOT EXISTS (SELECT 1 FROM access.operational_context() c WHERE c.role = 'ASSOCIATION_ADMIN'
                AND c.organization_id = OLD.organization_id AND c.assignment_id = NEW.reversed_by_id)
           OR EXISTS (SELECT 1 FROM billing.obligation o WHERE o.id = OLD.obligation_id AND o.kind = 'PERMIT')
           OR EXISTS (SELECT 1 FROM billing.refund f WHERE f.payment_id = OLD.id AND f.status <> 'REJECTED') THEN
            RAISE EXCEPTION 'Invalid payment change' USING ERRCODE = '42501';
        END IF;
    END IF;
    RETURN NEW;
END $$;

CREATE OR REPLACE FUNCTION permits.check_request() RETURNS trigger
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
    -- the first permit, which is written first, and rejection, cancellation and closing by the one who closes the request.
    author := CASE NEW.status WHEN 'APPROVED' THEN NEW.approved_by_id
                              WHEN 'ISSUED' THEN (SELECT p.issued_by_id FROM permits.permit p WHERE p.request_id = NEW.id AND p.replaces_id IS NULL)
                              ELSE NEW.closed_by_id END;
    IF NOT ((OLD.status = 'SUBMITTED' AND NEW.status IN ('APPROVED', 'REJECTED', 'CANCELLED'))
            OR (OLD.status = 'APPROVED' AND NEW.status IN ('CANCELLED', 'ISSUED', 'CLOSED_WITHOUT_ISSUE')))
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
       -- An approved request is cancelled only together with its obligation, while no payment settles it.
       OR (OLD.status = 'APPROVED' AND NEW.status = 'CANCELLED' AND (NOT EXISTS (SELECT 1 FROM billing.obligation o
            WHERE o.id = OLD.obligation_id AND o.outcome = 'CLOSED')
            OR EXISTS (SELECT 1 FROM billing.payment p WHERE p.obligation_id = OLD.obligation_id AND p.reversed_at IS NULL)))
       -- DOZ-05: a paid request without a permit is closed by the administrator once the full refund of its payment is
       -- executed and its obligation closed.
       OR (NEW.status = 'CLOSED_WITHOUT_ISSUE' AND (NOT EXISTS (SELECT 1 FROM access.role_assignment r WHERE r.id = author
                AND r.role = 'ASSOCIATION_ADMIN')
            OR NOT EXISTS (SELECT 1 FROM billing.obligation o JOIN billing.payment p ON p.obligation_id = o.id
                JOIN billing.refund f ON f.payment_id = p.id
                WHERE o.id = OLD.obligation_id AND o.outcome = 'CLOSED' AND p.reversed_at IS NULL AND f.status = 'EXECUTED'))) THEN
        RAISE EXCEPTION 'Invalid permit request change' USING ERRCODE = '42501';
    END IF;
    RETURN NEW;
END $$;

CREATE OR REPLACE FUNCTION permits.check_permit() RETURNS trigger
LANGUAGE plpgsql SECURITY DEFINER SET search_path = pg_catalog AS $$
DECLARE
    request permits.permit_request%ROWTYPE;
    previous permits.permit%ROWTYPE;
BEGIN
    IF TG_OP = 'UPDATE' THEN
        -- The only change is revocation: once, now, before the permit ends, by the administrator of the issuer in their
        -- own name. The content stays as it was issued.
        IF OLD.revoked_at IS NOT NULL OR NEW.revoked_at IS NULL
           OR (NEW.id, NEW.number, NEW.request_id, NEW.organization_id, NEW.person_id, NEW.product_id, NEW.product_version_id,
               NEW.holder_first_name, NEW.holder_last_name, NEW.starts_at, NEW.ends_at, NEW.amount, NEW.issued_by_id, NEW.issued_at,
               NEW.replaces_id)
              IS DISTINCT FROM (OLD.id, OLD.number, OLD.request_id, OLD.organization_id, OLD.person_id, OLD.product_id,
               OLD.product_version_id, OLD.holder_first_name, OLD.holder_last_name, OLD.starts_at, OLD.ends_at, OLD.amount,
               OLD.issued_by_id, OLD.issued_at, OLD.replaces_id)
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
    -- Every permit is issued unrevoked and now, by staff in their own name, for a person whose identity was checked and
    -- under the name the person has now. The obligation of its request is exempted, or settled by a payment that is
    -- neither reversed nor being refunded.
    IF NEW.revoked_at IS NOT NULL
       OR NEW.issued_at < transaction_timestamp() - interval '1 minute' OR NEW.issued_at > clock_timestamp() + interval '1 minute'
       OR NOT EXISTS (SELECT 1 FROM permits.product_version v WHERE v.id = NEW.product_version_id AND v.product_id = NEW.product_id)
       OR NOT EXISTS (SELECT 1 FROM people.person s WHERE s.id = NEW.person_id AND s.identity_status = 'VERIFIED'
            AND s.first_name = NEW.holder_first_name AND s.last_name = NEW.holder_last_name)
       OR (session_user = 'ribolov_app' AND NOT EXISTS (SELECT 1 FROM access.operational_context() c
            WHERE c.assignment_id = NEW.issued_by_id))
       OR NOT EXISTS (SELECT 1 FROM billing.obligation o WHERE o.id = request.obligation_id
            AND (o.outcome = 'EXEMPTED' OR (o.outcome IS NULL AND EXISTS (SELECT 1 FROM billing.payment p
                 WHERE p.obligation_id = o.id AND p.reversed_at IS NULL
                   AND NOT EXISTS (SELECT 1 FROM billing.refund f WHERE f.payment_id = p.id AND f.status <> 'REJECTED'))))) THEN
        RAISE EXCEPTION 'The permit does not match a paid request' USING ERRCODE = '23514';
    END IF;
    IF NEW.replaces_id IS NOT NULL THEN
        -- DOZ-12: the administrative replacement of a permit of the same request that the administrator of the issuer
        -- revoked at the moment of this issue. The same product version, end and amount, under the holder's corrected
        -- name; it starts when the replaced one did, or now if that has passed, so that two documents are never valid.
        SELECT * INTO previous FROM permits.permit p WHERE p.id = NEW.replaces_id;
        IF request.status IS DISTINCT FROM 'ISSUED' OR previous.request_id IS DISTINCT FROM NEW.request_id
           OR previous.revoked_at IS DISTINCT FROM NEW.issued_at OR previous.revoked_by_id IS DISTINCT FROM NEW.issued_by_id
           OR (NEW.organization_id, NEW.person_id, NEW.product_id, NEW.product_version_id, NEW.ends_at, NEW.amount)
              IS DISTINCT FROM (previous.organization_id, previous.person_id, previous.product_id, previous.product_version_id,
               previous.ends_at, previous.amount)
           OR NEW.starts_at <> greatest(previous.starts_at, NEW.issued_at)
           OR (NEW.holder_first_name, NEW.holder_last_name) = (previous.holder_first_name, previous.holder_last_name)
           OR NOT EXISTS (SELECT 1 FROM access.role_assignment r WHERE r.id = NEW.issued_by_id
                AND r.organization_id = NEW.organization_id AND r.role = 'ASSOCIATION_ADMIN') THEN
            RAISE EXCEPTION 'The permit does not replace a permit of its request' USING ERRCODE = '23514';
        END IF;
        RETURN NEW;
    END IF;
    -- DOZ-07 and DOZ-08: the first permit of an approved request, as entered, issued by staff of the issuer. An ON_DATE
    -- permit starts at midnight of its first day, an AT_ISSUE one when it is issued.
    IF request.status IS DISTINCT FROM 'APPROVED'
       OR (NEW.organization_id, NEW.person_id, NEW.product_version_id, NEW.ends_at, NEW.amount)
          IS DISTINCT FROM (request.organization_id, request.person_id, request.product_version_id, request.ends_at, request.amount)
       OR NEW.starts_at <> (CASE request.start_mode WHEN 'ON_DATE' THEN request.first_day::timestamp AT TIME ZONE 'Europe/Sarajevo'
                                                   ELSE NEW.issued_at END)
       OR NOT EXISTS (SELECT 1 FROM access.role_assignment r WHERE r.id = NEW.issued_by_id
            AND r.organization_id = NEW.organization_id AND r.role IN ('ASSOCIATION_ADMIN', 'OPERATOR'))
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

ALTER TABLE billing.refund ENABLE ROW LEVEL SECURITY;

-- Nothing is deleted. A refund changes its status and the data of that step.
REVOKE UPDATE, DELETE ON billing.refund FROM ribolov_app;
GRANT UPDATE(status, decided_by_id, decided_at, rejection_reason, method, paid_on, reference, executed_by_id, executed_at, version)
    ON billing.refund TO ribolov_app;

-- Staff of the association read its refunds; only its administrator requests, decides and executes one.
CREATE POLICY refund_read ON billing.refund FOR SELECT TO ribolov_app
USING (EXISTS (SELECT 1 FROM access.operational_context() c WHERE c.role IN ('ASSOCIATION_ADMIN', 'OPERATOR')
    AND c.organization_id = refund.organization_id));
CREATE POLICY refund_insert ON billing.refund FOR INSERT TO ribolov_app
WITH CHECK (EXISTS (SELECT 1 FROM access.operational_context() c WHERE c.role = 'ASSOCIATION_ADMIN'
    AND c.organization_id = refund.organization_id AND c.assignment_id = refund.requested_by_id));
CREATE POLICY refund_update ON billing.refund FOR UPDATE TO ribolov_app
USING (EXISTS (SELECT 1 FROM access.operational_context() c WHERE c.role = 'ASSOCIATION_ADMIN'
    AND c.organization_id = refund.organization_id))
WITH CHECK (EXISTS (SELECT 1 FROM access.operational_context() c WHERE c.role = 'ASSOCIATION_ADMIN'
    AND c.organization_id = refund.organization_id));
