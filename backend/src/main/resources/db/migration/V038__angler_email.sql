-- Delivery addresses come from a verified sign-in, never from the editable contact in the people register.
CREATE TABLE notifications.angler_contact (
    id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    account_id uuid NOT NULL UNIQUE REFERENCES people.person_account(id) ON DELETE CASCADE,
    email varchar(254) CHECK (email <> '' AND email = lower(btrim(email)))
);
ALTER TABLE notifications.angler_contact ENABLE ROW LEVEL SECURITY;
REVOKE INSERT, UPDATE, DELETE ON notifications.angler_contact FROM ribolov_app;

-- Only accepted links have a reliably recorded verified address on upgrade. Others wait for the next login.
INSERT INTO notifications.angler_contact(account_id, email)
SELECT a.id, i.email FROM people.account_invitation i JOIN people.person_account a ON a.id = i.accepted_account_id
WHERE a.ended_at IS NULL AND i.accepted_at IS NOT NULL;

CREATE FUNCTION notifications.link_contact() RETURNS trigger
LANGUAGE plpgsql SECURITY DEFINER SET search_path = pg_catalog AS $$
BEGIN
    IF NEW.ended_at IS NOT NULL THEN
        UPDATE notifications.angler_contact SET email = NULL WHERE account_id = NEW.id;
    ELSIF nullif(current_setting('ribolov.verified_email', true), '') IS NOT NULL THEN
        INSERT INTO notifications.angler_contact(account_id, email)
        VALUES (NEW.id, current_setting('ribolov.verified_email', true));
    END IF;
    RETURN NULL;
END $$;
CREATE TRIGGER link_contact AFTER INSERT OR UPDATE OF ended_at ON people.person_account
    FOR EACH ROW EXECUTE FUNCTION notifications.link_contact();

-- Only the current link of the authenticated principal. An unverified login clears any previous address.
CREATE FUNCTION notifications.sync_contact() RETURNS void
LANGUAGE sql SECURITY DEFINER SET search_path = pg_catalog AS $$
    INSERT INTO notifications.angler_contact(account_id, email)
    SELECT a.id, nullif(current_setting('ribolov.verified_email', true), '')
    FROM people.person_account a JOIN access.application_user u ON u.id = a.user_id
    WHERE u.issuer = current_setting('ribolov.issuer', true) AND u.subject = current_setting('ribolov.subject', true)
      AND a.ended_at IS NULL AND u.active
    ON CONFLICT (account_id) DO UPDATE SET email = excluded.email
        WHERE notifications.angler_contact.email IS DISTINCT FROM excluded.email
$$;
REVOKE ALL ON FUNCTION notifications.sync_contact() FROM PUBLIC;
GRANT EXECUTE ON FUNCTION notifications.sync_contact() TO ribolov_app;

-- A durable queue, not a second copy of the personal data or the document. No historical deliveries on upgrade.
CREATE TABLE notifications.angler_email (
    id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    contact_id uuid NOT NULL REFERENCES notifications.angler_contact(id),
    kind varchar(32) NOT NULL,
    membership_id uuid REFERENCES membership.membership(id),
    payment_id uuid REFERENCES billing.payment(id),
    permit_id uuid REFERENCES permits.permit(id),
    attempts integer NOT NULL DEFAULT 0 CHECK (attempts BETWEEN 0 AND 5),
    next_attempt_at timestamptz NOT NULL,
    sent_at timestamptz,
    skipped_at timestamptz,
    CHECK (sent_at IS NULL OR skipped_at IS NULL),
    CHECK (num_nonnulls(membership_id, payment_id, permit_id) = 1 AND (
        (membership_id IS NOT NULL AND kind = 'MEMBERSHIP_APPROVED') OR
        (payment_id IS NOT NULL AND kind IN ('MEMBERSHIP_PAID','PERMIT_PAID')) OR
        (permit_id IS NOT NULL AND kind IN ('PERMIT_ISSUED','PERMIT_REVOKED'))
    ))
);
CREATE UNIQUE INDEX uq_angler_email_event ON notifications.angler_email(kind, coalesce(membership_id, payment_id, permit_id));
CREATE INDEX ix_angler_email_due ON notifications.angler_email(next_attempt_at, id)
    WHERE sent_at IS NULL AND skipped_at IS NULL AND attempts < 5;
ALTER TABLE notifications.angler_email ENABLE ROW LEVEL SECURITY;
REVOKE INSERT, UPDATE, DELETE ON notifications.angler_email FROM ribolov_app;
GRANT UPDATE(attempts, next_attempt_at, sent_at, skipped_at) ON notifications.angler_email TO ribolov_app;
CREATE POLICY email_worker_read ON notifications.angler_email FOR SELECT TO ribolov_app
    USING (current_setting('ribolov.angler_mail_worker', true) = 'true');
CREATE POLICY email_worker_update ON notifications.angler_email FOR UPDATE TO ribolov_app
    USING (current_setting('ribolov.angler_mail_worker', true) = 'true' AND sent_at IS NULL AND skipped_at IS NULL AND attempts < 5)
    WITH CHECK (current_setting('ribolov.angler_mail_worker', true) = 'true');

CREATE FUNCTION notifications.active_angler(target uuid) RETURNS boolean
LANGUAGE sql STABLE SECURITY DEFINER SET search_path = pg_catalog AS $$
    SELECT EXISTS (SELECT 1 FROM access.application_user u JOIN access.role_assignment r ON r.user_id = u.id
        WHERE u.id = target AND u.active AND r.role = 'ANGLER' AND r.organization_id IS NULL
          AND r.valid_from <= CURRENT_TIMESTAMP AND (r.valid_until IS NULL OR CURRENT_TIMESTAMP < r.valid_until)
          AND (r.revoked_at IS NULL OR CURRENT_TIMESTAMP < r.revoked_at))
$$;

-- Executed in the original transaction, including free permits, replacements and refund revocations.
CREATE FUNCTION notifications.queue_angler_email() RETURNS trigger
LANGUAGE plpgsql SECURITY DEFINER SET search_path = pg_catalog AS $$
DECLARE
    recipient uuid;
    event_kind text;
    event_time timestamptz;
    season uuid;
    payment uuid;
    document uuid;
BEGIN
    IF TG_TABLE_SCHEMA = 'membership' THEN
        recipient := NEW.person_id;
        event_kind := 'MEMBERSHIP_APPROVED';
        event_time := NEW.decided_at;
        season := NEW.id;
    ELSIF TG_TABLE_SCHEMA = 'billing' THEN
        SELECT o.person_id, CASE o.kind WHEN 'PERMIT' THEN 'PERMIT_PAID' ELSE 'MEMBERSHIP_PAID' END
        INTO recipient, event_kind FROM billing.obligation o WHERE o.id = NEW.obligation_id;
        payment := NEW.id;
        event_time := NEW.recorded_at;
    ELSE
        recipient := NEW.person_id;
        document := NEW.id;
        IF TG_OP = 'INSERT' THEN
            event_kind := 'PERMIT_ISSUED';
            event_time := NEW.issued_at;
        ELSE
            event_kind := 'PERMIT_REVOKED';
            event_time := NEW.revoked_at;
        END IF;
    END IF;

    INSERT INTO notifications.angler_email(contact_id, kind, membership_id, payment_id, permit_id, next_attempt_at)
    SELECT c.id, event_kind, season, payment, document, event_time
    FROM people.person_account a JOIN notifications.angler_contact c ON c.account_id = a.id
    WHERE a.person_id = recipient AND a.ended_at IS NULL AND a.linked_at <= event_time
      AND c.email IS NOT NULL AND notifications.active_angler(a.user_id)
    ON CONFLICT DO NOTHING;
    RETURN NULL;
END $$;
CREATE TRIGGER mail_membership AFTER UPDATE OF status ON membership.membership
    FOR EACH ROW WHEN (OLD.status = 'REQUESTED' AND NEW.status = 'APPROVED')
    EXECUTE FUNCTION notifications.queue_angler_email();
CREATE TRIGGER mail_payment AFTER INSERT ON billing.payment
    FOR EACH ROW WHEN (NEW.reversed_at IS NULL) EXECUTE FUNCTION notifications.queue_angler_email();
CREATE TRIGGER mail_issue AFTER INSERT ON permits.permit
    FOR EACH ROW EXECUTE FUNCTION notifications.queue_angler_email();
CREATE TRIGGER mail_revocation AFTER UPDATE OF revoked_at ON permits.permit
    FOR EACH ROW WHEN (OLD.revoked_at IS NULL AND NEW.revoked_at IS NOT NULL)
    EXECUTE FUNCTION notifications.queue_angler_email();

-- Only the selected pending message can reveal its address. Drop obsolete notices on retry.
CREATE FUNCTION notifications.deliverable_contact() RETURNS uuid
LANGUAGE sql STABLE SECURITY DEFINER SET search_path = pg_catalog AS $$
    SELECT c.id
    FROM notifications.angler_email e JOIN notifications.angler_contact c ON c.id = e.contact_id
    JOIN people.person_account a ON a.id = c.account_id
    WHERE current_setting('ribolov.angler_mail_worker', true) = 'true'
      AND e.id = nullif(current_setting('ribolov.angler_mail_id', true), '')::uuid
      AND e.sent_at IS NULL AND e.skipped_at IS NULL AND e.attempts < 5 AND e.next_attempt_at <= clock_timestamp()
      AND a.ended_at IS NULL AND notifications.active_angler(a.user_id)
      AND (EXISTS (SELECT 1 FROM membership.membership m WHERE m.id = e.membership_id AND m.status = 'APPROVED')
        OR EXISTS (SELECT 1 FROM billing.payment p WHERE p.id = e.payment_id AND p.reversed_at IS NULL)
        OR EXISTS (SELECT 1 FROM permits.permit p WHERE p.id = e.permit_id AND
            (e.kind = 'PERMIT_REVOKED' OR (p.revoked_at IS NULL AND p.ends_at > CURRENT_TIMESTAMP))))
$$;
REVOKE ALL ON FUNCTION notifications.link_contact(), notifications.active_angler(uuid),
    notifications.queue_angler_email(), notifications.deliverable_contact() FROM PUBLIC;
GRANT EXECUTE ON FUNCTION notifications.deliverable_contact() TO ribolov_app;
CREATE POLICY selected_angler_contact ON notifications.angler_contact FOR SELECT TO ribolov_app
    USING (id = notifications.deliverable_contact());
