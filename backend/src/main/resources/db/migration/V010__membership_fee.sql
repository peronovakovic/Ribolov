-- Membership fee: an obligation for every approved membership, full payments recorded by staff, reversals
-- of wrongly entered payments, and the administrator's decisions to exempt a member or close an obligation.

-- A category marked in advance lets the administrator exempt its members from paying (CLA-02).
ALTER TABLE membership.membership_category ADD COLUMN exemption_allowed boolean NOT NULL DEFAULT false;
GRANT UPDATE(exemption_allowed) ON membership.membership_category TO ribolov_app;

CREATE TABLE billing.obligation (
    id uuid PRIMARY KEY,
    version bigint NOT NULL DEFAULT 0,
    organization_id uuid NOT NULL,
    membership_id uuid NOT NULL,
    -- The amount of the price the membership was requested under, in BAM. It never changes.
    amount numeric(10,2) NOT NULL CHECK (amount > 0),
    created_at timestamptz NOT NULL,
    due_date date NOT NULL,
    -- A final decision of the administrator. Without one, the state follows from the payments.
    outcome varchar(20) CHECK (outcome IN ('EXEMPTED', 'CLOSED')),
    decided_at timestamptz,
    decided_by_id uuid,
    decision_reason varchar(1000) CHECK (length(btrim(decision_reason)) > 0),
    CONSTRAINT fk_obligation_organization FOREIGN KEY (organization_id) REFERENCES organizations.organization(id),
    CONSTRAINT fk_obligation_membership FOREIGN KEY (membership_id) REFERENCES membership.membership(id),
    CONSTRAINT fk_obligation_decision_author FOREIGN KEY (decided_by_id) REFERENCES access.role_assignment(id),
    CONSTRAINT uq_obligation_membership UNIQUE (membership_id),
    CONSTRAINT ck_obligation_decision CHECK (num_nonnulls(outcome, decided_at, decided_by_id, decision_reason) IN (0, 4))
);
CREATE INDEX ix_obligation_organization ON billing.obligation(organization_id, due_date);
CREATE INDEX ix_obligation_decision_author ON billing.obligation(decided_by_id);

CREATE TABLE billing.payment (
    id uuid PRIMARY KEY,
    version bigint NOT NULL DEFAULT 0,
    organization_id uuid NOT NULL,
    obligation_id uuid NOT NULL,
    method varchar(20) NOT NULL CHECK (method IN ('CASH', 'BANK_TRANSFER')),
    amount numeric(10,2) NOT NULL CHECK (amount > 0),
    collected_on date NOT NULL,
    -- The cash receipt number or the bank transaction reference from the statement.
    reference varchar(100) NOT NULL CHECK (length(btrim(reference)) > 0),
    note varchar(1000),
    -- Chosen by the client for one submission: repeating it returns this payment instead of a second one.
    operation_key uuid NOT NULL,
    recorded_by_id uuid NOT NULL,
    recorded_at timestamptz NOT NULL,
    -- The administrator's reversal of a wrongly entered payment. The payment itself never changes.
    reversed_at timestamptz,
    reversed_by_id uuid,
    reversal_reason varchar(1000) CHECK (length(btrim(reversal_reason)) > 0),
    CONSTRAINT fk_payment_organization FOREIGN KEY (organization_id) REFERENCES organizations.organization(id),
    CONSTRAINT fk_payment_obligation FOREIGN KEY (obligation_id) REFERENCES billing.obligation(id),
    CONSTRAINT fk_payment_author FOREIGN KEY (recorded_by_id) REFERENCES access.role_assignment(id),
    CONSTRAINT fk_payment_reversal_author FOREIGN KEY (reversed_by_id) REFERENCES access.role_assignment(id),
    CONSTRAINT uq_payment_operation UNIQUE (organization_id, operation_key),
    CONSTRAINT ck_payment_reversal CHECK (num_nonnulls(reversed_at, reversed_by_id, reversal_reason) IN (0, 3))
);
CREATE INDEX ix_payment_obligation ON billing.payment(obligation_id);
CREATE INDEX ix_payment_author ON billing.payment(recorded_by_id);
CREATE INDEX ix_payment_reversal_author ON billing.payment(reversed_by_id);
-- One full payment settles an obligation; a reversed payment no longer counts and frees its reference.
CREATE UNIQUE INDEX uq_payment_settles ON billing.payment(obligation_id) WHERE reversed_at IS NULL;
CREATE UNIQUE INDEX uq_payment_bank_reference ON billing.payment(organization_id, upper(reference))
    WHERE method = 'BANK_TRANSFER' AND reversed_at IS NULL;
CREATE UNIQUE INDEX uq_payment_cash_receipt ON billing.payment(organization_id, (extract(year FROM collected_on)), upper(reference))
    WHERE method = 'CASH' AND reversed_at IS NULL;

CREATE FUNCTION billing.check_obligation() RETURNS trigger
LANGUAGE plpgsql SECURITY DEFINER SET search_path = pg_catalog AS $$
BEGIN
    IF TG_OP = 'INSERT' THEN
        -- An obligation belongs to the association of an approved membership and keeps the amount of its price.
        -- The application opens it when the request is approved; earlier approvals are filled in by migration.
        IF NOT EXISTS (SELECT 1 FROM membership.membership m JOIN membership.membership_fee f ON f.id = m.fee_id
                WHERE m.id = NEW.membership_id AND m.organization_id = NEW.organization_id AND f.amount = NEW.amount
                  AND (m.status = 'APPROVED' OR (session_user <> 'ribolov_app' AND m.status IN ('SUSPENDED', 'TERMINATED')))) THEN
            RAISE EXCEPTION 'Obligation does not match an approved membership' USING ERRCODE = '23514';
        END IF;
        IF session_user = 'ribolov_app' AND NEW.outcome IS NOT NULL THEN
            RAISE EXCEPTION 'An obligation starts without a decision' USING ERRCODE = '42501';
        END IF;
    ELSIF session_user = 'ribolov_app' THEN
        -- The administrator decides once, in their own name, while no payment settles the obligation;
        -- only members of a category that allows it are exempted.
        IF OLD.outcome IS NOT NULL OR NEW.outcome IS NULL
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
CREATE TRIGGER check_obligation BEFORE INSERT OR UPDATE ON billing.obligation
FOR EACH ROW EXECUTE FUNCTION billing.check_obligation();

CREATE FUNCTION billing.check_payment() RETURNS trigger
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
        -- Only the administrator reverses a payment, once and in their own name.
        IF OLD.reversed_at IS NOT NULL OR NEW.reversed_at IS NULL
           OR NOT EXISTS (SELECT 1 FROM access.operational_context() c WHERE c.role = 'ASSOCIATION_ADMIN'
                AND c.organization_id = OLD.organization_id AND c.assignment_id = NEW.reversed_by_id) THEN
            RAISE EXCEPTION 'Invalid payment change' USING ERRCODE = '42501';
        END IF;
    END IF;
    RETURN NEW;
END $$;
CREATE TRIGGER check_payment BEFORE INSERT OR UPDATE ON billing.payment
FOR EACH ROW EXECUTE FUNCTION billing.check_payment();

ALTER TABLE billing.obligation ENABLE ROW LEVEL SECURITY;
ALTER TABLE billing.payment ENABLE ROW LEVEL SECURITY;

-- Nothing is deleted. Only the decision on an obligation and the reversal of a payment are written later.
REVOKE UPDATE, DELETE ON billing.obligation, billing.payment FROM ribolov_app;
GRANT UPDATE(outcome, decided_at, decided_by_id, decision_reason, version) ON billing.obligation TO ribolov_app;
GRANT UPDATE(reversed_at, reversed_by_id, reversal_reason, version) ON billing.payment TO ribolov_app;

-- Staff of the association see its obligations; the approval of a request by staff opens one.
CREATE POLICY obligation_read ON billing.obligation FOR SELECT TO ribolov_app
USING (EXISTS (SELECT 1 FROM access.operational_context() c WHERE c.organization_id = obligation.organization_id));
CREATE POLICY obligation_insert ON billing.obligation FOR INSERT TO ribolov_app
WITH CHECK (EXISTS (SELECT 1 FROM access.operational_context() c WHERE c.organization_id = obligation.organization_id));
-- Staff lock an obligation while they record a payment; the trigger leaves every change to the administrator.
CREATE POLICY obligation_update ON billing.obligation FOR UPDATE TO ribolov_app
USING (EXISTS (SELECT 1 FROM access.operational_context() c WHERE c.organization_id = obligation.organization_id))
WITH CHECK (EXISTS (SELECT 1 FROM access.operational_context() c WHERE c.organization_id = obligation.organization_id));

-- A payment is written by staff in their own name; only the administrator reverses one.
CREATE POLICY payment_read ON billing.payment FOR SELECT TO ribolov_app
USING (EXISTS (SELECT 1 FROM access.operational_context() c WHERE c.organization_id = payment.organization_id));
CREATE POLICY payment_insert ON billing.payment FOR INSERT TO ribolov_app
WITH CHECK (EXISTS (SELECT 1 FROM access.operational_context() c
    WHERE c.organization_id = payment.organization_id AND c.assignment_id = payment.recorded_by_id));
CREATE POLICY payment_update ON billing.payment FOR UPDATE TO ribolov_app
USING (EXISTS (SELECT 1 FROM access.operational_context() c
    WHERE c.role = 'ASSOCIATION_ADMIN' AND c.organization_id = payment.organization_id))
WITH CHECK (EXISTS (SELECT 1 FROM access.operational_context() c
    WHERE c.role = 'ASSOCIATION_ADMIN' AND c.organization_id = payment.organization_id));

-- Memberships approved before this migration owe the fee from the moment of their approval.
INSERT INTO billing.obligation(id, organization_id, membership_id, amount, created_at, due_date)
SELECT gen_random_uuid(), m.organization_id, m.id, f.amount, a.approved_at,
       greatest(m.start_date, (a.approved_at AT TIME ZONE 'Europe/Sarajevo')::date)
FROM membership.membership m
JOIN membership.membership_fee f ON f.id = m.fee_id
JOIN (SELECT e.membership_id, min(e.occurred_at) AS approved_at FROM membership.membership_event e
      WHERE e.previous_status = 'REQUESTED' AND e.new_status = 'APPROVED' GROUP BY e.membership_id) a ON a.membership_id = m.id
WHERE m.status IN ('APPROVED', 'SUSPENDED', 'TERMINATED');
