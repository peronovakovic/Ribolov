-- The admission decision is visible to the angler, the staff audit trail and its reasons stay private.
ALTER TABLE membership.membership ADD COLUMN decided_at timestamptz
    CHECK (decided_at IS NULL OR (status IN ('APPROVED','REJECTED','SUSPENDED','TERMINATED') AND decided_at >= requested_at));
UPDATE membership.membership m SET decided_at = e.decided_at
FROM (SELECT membership_id, min(occurred_at) AS decided_at FROM membership.membership_event
      WHERE previous_status = 'REQUESTED' AND new_status IN ('APPROVED', 'REJECTED') GROUP BY membership_id) e
WHERE e.membership_id = m.id;
GRANT UPDATE(decided_at) ON membership.membership TO ribolov_app;

CREATE FUNCTION membership.keep_admission_time() RETURNS trigger
LANGUAGE plpgsql SET search_path = pg_catalog AS $$
BEGIN
    IF NEW.decided_at IS DISTINCT FROM OLD.decided_at
       AND NOT (OLD.status = 'REQUESTED' AND NEW.status IN ('APPROVED','REJECTED') AND OLD.decided_at IS NULL) THEN
        RAISE EXCEPTION 'Invalid membership decision time' USING ERRCODE = '42501';
    END IF;
    RETURN NEW;
END $$;
CREATE TRIGGER keep_admission_time BEFORE UPDATE OF decided_at ON membership.membership
    FOR EACH ROW EXECUTE FUNCTION membership.keep_admission_time();

-- Only the read state is stored here. An account link and exactly one source identify a receipt.
CREATE TABLE notifications.notification_read (
    id uuid PRIMARY KEY,
    account_id uuid NOT NULL REFERENCES people.person_account(id),
    kind varchar(32) NOT NULL,
    membership_id uuid REFERENCES membership.membership(id),
    request_id uuid REFERENCES permits.permit_request(id),
    permit_id uuid REFERENCES permits.permit(id),
    payment_id uuid REFERENCES billing.payment(id),
    read_at timestamptz NOT NULL,
    CONSTRAINT ck_notification_source CHECK (num_nonnulls(membership_id, request_id, permit_id, payment_id) = 1 AND (
        (membership_id IS NOT NULL AND kind IN ('MEMBERSHIP_APPROVED','MEMBERSHIP_REJECTED')) OR
        (request_id IS NOT NULL AND kind IN ('REQUEST_APPROVED','REQUEST_REJECTED','REQUEST_EXPIRED')) OR
        (permit_id IS NOT NULL AND kind IN ('PERMIT_ISSUED','PERMIT_EXPIRED','PERMIT_REVOKED')) OR
        (payment_id IS NOT NULL AND kind IN ('MEMBERSHIP_PAID','PERMIT_PAID'))
    ))
);
CREATE UNIQUE INDEX uq_notification_read ON notifications.notification_read
    (account_id, kind, coalesce(membership_id, request_id, permit_id, payment_id));
ALTER TABLE notifications.notification_read ENABLE ROW LEVEL SECURITY;
REVOKE UPDATE, DELETE ON notifications.notification_read FROM ribolov_app;

CREATE POLICY read_own_receipts ON notifications.notification_read FOR SELECT TO ribolov_app
USING (EXISTS (SELECT 1 FROM people.person_account a WHERE a.id = account_id
    AND a.ended_at IS NULL AND a.person_id = people.angler_person()));
CREATE POLICY insert_own_receipts ON notifications.notification_read FOR INSERT TO ribolov_app
WITH CHECK (EXISTS (SELECT 1 FROM people.person_account a WHERE a.id = account_id
    AND a.ended_at IS NULL AND a.person_id = people.angler_person() AND (
        EXISTS (SELECT 1 FROM membership.membership m WHERE m.id = notification_read.membership_id AND m.person_id = a.person_id)
        OR EXISTS (SELECT 1 FROM permits.permit_request r WHERE r.id = notification_read.request_id AND r.person_id = a.person_id)
        OR EXISTS (SELECT 1 FROM permits.permit p WHERE p.id = notification_read.permit_id AND p.person_id = a.person_id)
        OR EXISTS (SELECT 1 FROM billing.payment p JOIN billing.obligation o ON o.id = p.obligation_id
                   WHERE p.id = notification_read.payment_id AND o.person_id = a.person_id)
    )));
