-- An angler sends a permit request from the portal, follows it and may withdraw it until staff decide (DOZ-04). The first
-- request to an association introduces the person to it. An approved request that is not paid in time expires by itself
-- (DOZ-05), and the association states how its fees are paid (UPL-02).

ALTER TABLE organizations.organization ADD COLUMN payment_instructions varchar(1000);
GRANT UPDATE(payment_instructions) ON organizations.organization TO ribolov_app;

-- Who entered the request: staff at the association, or the person themselves through the portal.
ALTER TABLE permits.permit_request
    ADD COLUMN channel varchar(20) NOT NULL DEFAULT 'STAFF',
    ADD COLUMN expired_at timestamptz,
    ADD CONSTRAINT permit_request_channel_check CHECK (channel IN ('STAFF', 'PORTAL')),
    DROP CONSTRAINT permit_request_status_check,
    DROP CONSTRAINT ck_request_status,
    ADD CONSTRAINT permit_request_status_check
        CHECK (status IN ('SUBMITTED', 'APPROVED', 'EXPIRED', 'ISSUED', 'REJECTED', 'CANCELLED', 'CLOSED_WITHOUT_ISSUE')),
    -- The moment of expiry is kept when an expired request is later issued, cancelled or closed.
    ADD CONSTRAINT ck_request_status CHECK (
        (status = 'SUBMITTED' AND approved_at IS NULL AND closed_at IS NULL AND expired_at IS NULL)
        OR (status = 'APPROVED' AND approved_at IS NOT NULL AND closed_at IS NULL AND expired_at IS NULL)
        OR (status = 'EXPIRED' AND approved_at IS NOT NULL AND closed_at IS NULL AND expired_at IS NOT NULL)
        OR (status = 'ISSUED' AND approved_at IS NOT NULL AND closed_at IS NULL)
        OR (status = 'REJECTED' AND approved_at IS NULL AND closed_at IS NOT NULL AND expired_at IS NULL)
        OR (status = 'CANCELLED' AND closed_at IS NOT NULL AND (expired_at IS NULL OR approved_at IS NOT NULL))
        OR (status = 'CLOSED_WITHOUT_ISSUE' AND approved_at IS NOT NULL AND closed_at IS NOT NULL));
GRANT UPDATE(expired_at) ON permits.permit_request TO ribolov_app;

-- Sending the same request twice from the portal, such as by a repeated click, leaves one request.
CREATE UNIQUE INDEX uq_request_portal_submitted ON permits.permit_request(person_id, product_version_id, first_day)
    WHERE channel = 'PORTAL' AND status = 'SUBMITTED';
CREATE INDEX ix_request_payment_due ON permits.permit_request(payment_due_at) WHERE status = 'APPROVED';

-- Whether an assignment is the angler role of the account that represents the person now. For the application it is also
-- the role chosen for this transaction, so that nobody acts in another person's name.
CREATE FUNCTION people.angler_author(target_assignment uuid, target_person uuid) RETURNS boolean
LANGUAGE sql STABLE SECURITY DEFINER SET search_path = pg_catalog AS $$
    SELECT EXISTS (SELECT 1 FROM access.role_assignment r JOIN people.person_account a ON a.user_id = r.user_id AND a.ended_at IS NULL
            WHERE r.id = target_assignment AND r.role = 'ANGLER' AND r.organization_id IS NULL AND a.person_id = target_person)
       AND (session_user <> 'ribolov_app' OR (people.angler_person() IS NOT DISTINCT FROM target_person
            AND nullif(current_setting('ribolov.operation_assignment_id', true), '')::uuid IS NOT DISTINCT FROM target_assignment))
$$;

-- An association keeps a person that its staff recorded, or that introduced themselves while it is active.
CREATE OR REPLACE FUNCTION people.check_registration() RETURNS trigger
LANGUAGE plpgsql SECURITY DEFINER SET search_path = pg_catalog AS $$
BEGIN
    IF NOT EXISTS (SELECT 1 FROM access.role_assignment r JOIN organizations.organization o ON o.id = r.organization_id
            WHERE r.id = NEW.registered_by_id AND r.organization_id = NEW.organization_id
              AND o.type = 'ASSOCIATION' AND r.role IN ('ASSOCIATION_ADMIN', 'OPERATOR'))
       AND NOT (people.angler_author(NEW.registered_by_id, NEW.person_id) AND organizations.site_association(NEW.organization_id)) THEN
        RAISE EXCEPTION 'A person is recorded by staff of the same association' USING ERRCODE = '23514';
    END IF;
    RETURN NEW;
END $$;

-- Nothing settles the obligation: no decision ended it and no payment stands.
CREATE FUNCTION billing.obligation_unsettled(target uuid) RETURNS boolean
LANGUAGE sql STABLE SECURITY DEFINER SET search_path = pg_catalog AS $$
    SELECT EXISTS (SELECT 1 FROM billing.obligation o WHERE o.id = target AND o.outcome IS NULL
        AND NOT EXISTS (SELECT 1 FROM billing.payment p WHERE p.obligation_id = o.id AND p.reversed_at IS NULL))
$$;

-- The background job that expires requests. It acts for no user and turns the mode on for one transaction.
CREATE FUNCTION permits.expiry_worker() RETURNS boolean
LANGUAGE sql STABLE SECURITY DEFINER SET search_path = pg_catalog AS $$
    SELECT current_setting('ribolov.permit_expiry_worker', true) IS NOT DISTINCT FROM 'true'
       AND coalesce(current_setting('ribolov.subject', true), '') = ''
$$;

CREATE OR REPLACE FUNCTION permits.check_request() RETURNS trigger
LANGUAGE plpgsql SECURITY DEFINER SET search_path = pg_catalog AS $$
DECLARE
    author uuid;
BEGIN
    IF TG_OP = 'INSERT' THEN
        -- Entered as submitted by staff of the issuer, or through the portal by the person the request is for, in their
        -- own name, for a person the association keeps, not for a past day, under the published version of a product in sale that is offered on the first day, at its price,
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
           OR (NEW.channel = 'STAFF' AND (NOT EXISTS (SELECT 1 FROM access.role_assignment r WHERE r.id = NEW.submitted_by_id
                AND r.organization_id = NEW.organization_id AND r.role IN ('ASSOCIATION_ADMIN', 'OPERATOR'))
                OR (session_user = 'ribolov_app' AND NOT EXISTS (SELECT 1 FROM access.operational_context() c
                    WHERE c.assignment_id = NEW.submitted_by_id))))
           OR (NEW.channel = 'PORTAL' AND (NOT people.angler_author(NEW.submitted_by_id, NEW.person_id)
                OR NOT organizations.site_association(NEW.organization_id))) THEN
            RAISE EXCEPTION 'Invalid permit request' USING ERRCODE = '23514';
        END IF;
        RETURN NEW;
    END IF;
    IF (NEW.id, NEW.organization_id, NEW.person_id, NEW.product_version_id, NEW.start_mode, NEW.first_day, NEW.ends_at,
        NEW.amount, NEW.channel, NEW.submitted_by_id, NEW.submitted_at)
       IS DISTINCT FROM (OLD.id, OLD.organization_id, OLD.person_id, OLD.product_version_id, OLD.start_mode, OLD.first_day,
        OLD.ends_at, OLD.amount, OLD.channel, OLD.submitted_by_id, OLD.submitted_at) THEN
        RAISE EXCEPTION 'The content of a request never changes' USING ERRCODE = '42501';
    END IF;
    IF NEW.status = OLD.status THEN
        IF (NEW.approved_by_id, NEW.approved_at, NEW.payment_due_at, NEW.obligation_id, NEW.expired_at, NEW.closed_by_id,
            NEW.closed_at, NEW.close_reason)
           IS DISTINCT FROM (OLD.approved_by_id, OLD.approved_at, OLD.payment_due_at, OLD.obligation_id, OLD.expired_at,
            OLD.closed_by_id, OLD.closed_at, OLD.close_reason) THEN
            RAISE EXCEPTION 'A request changes only with its status' USING ERRCODE = '42501';
        END IF;
        RETURN NEW;
    END IF;
    IF NEW.status = 'EXPIRED' THEN
        -- DOZ-05: the system, and nobody in person, expires an approved request whose payment is overdue. Locking the
        -- obligation waits for a payment that is being recorded, which the check below then sees.
        PERFORM 1 FROM billing.obligation o WHERE o.id = OLD.obligation_id FOR UPDATE;
        IF OLD.status <> 'APPROVED' OR OLD.payment_due_at > NEW.expired_at
           OR (NEW.approved_by_id, NEW.approved_at, NEW.payment_due_at, NEW.obligation_id)
              IS DISTINCT FROM (OLD.approved_by_id, OLD.approved_at, OLD.payment_due_at, OLD.obligation_id)
           OR NEW.expired_at < transaction_timestamp() - interval '1 minute' OR NEW.expired_at > clock_timestamp() + interval '1 minute'
           OR NOT billing.obligation_unsettled(OLD.obligation_id)
           OR (session_user = 'ribolov_app' AND NOT permits.expiry_worker()) THEN
            RAISE EXCEPTION 'Only an overdue unpaid request expires' USING ERRCODE = '42501';
        END IF;
        RETURN NEW;
    END IF;
    IF NEW.expired_at IS DISTINCT FROM OLD.expired_at THEN
        RAISE EXCEPTION 'The expiry of a request never changes' USING ERRCODE = '42501';
    END IF;
    -- Every other step is taken by staff of the issuer in their own name: approval by its approver, issue by the issuer
    -- of the first permit, which is written first, and rejection, cancellation and closing by the one who closes the
    -- request. The person who sent a request through the portal may withdraw it while nobody has decided on it.
    author := CASE NEW.status WHEN 'APPROVED' THEN NEW.approved_by_id
                              WHEN 'ISSUED' THEN (SELECT p.issued_by_id FROM permits.permit p WHERE p.request_id = NEW.id AND p.replaces_id IS NULL)
                              ELSE NEW.closed_by_id END;
    IF NOT ((OLD.status = 'SUBMITTED' AND NEW.status IN ('APPROVED', 'REJECTED', 'CANCELLED'))
            OR (OLD.status IN ('APPROVED', 'EXPIRED') AND NEW.status IN ('CANCELLED', 'ISSUED', 'CLOSED_WITHOUT_ISSUE')))
       OR author IS NULL
       OR (NOT (OLD.status = 'SUBMITTED' AND NEW.status = 'CANCELLED' AND OLD.channel = 'PORTAL'
                AND people.angler_author(author, OLD.person_id))
            AND (NOT EXISTS (SELECT 1 FROM access.role_assignment r WHERE r.id = author
                    AND r.organization_id = OLD.organization_id AND r.role IN ('ASSOCIATION_ADMIN', 'OPERATOR'))
                OR (session_user = 'ribolov_app' AND NOT EXISTS (SELECT 1 FROM access.operational_context() c
                    WHERE c.assignment_id = author))))
       -- The approval is written once: with an obligation of the request's person and amount, opened for it by the
       -- issuer, for a person whose identity was checked, due no later than the permit ends.
       OR (OLD.status = 'SUBMITTED' AND NEW.status = 'APPROVED' AND (NEW.payment_due_at > OLD.ends_at
            OR NOT EXISTS (SELECT 1 FROM billing.obligation o JOIN people.person s ON s.id = o.person_id
                WHERE o.id = NEW.obligation_id AND o.kind = 'PERMIT' AND o.organization_id = OLD.organization_id
                  AND o.person_id = OLD.person_id AND o.amount = OLD.amount AND s.identity_status = 'VERIFIED'
                  AND (o.outcome IS NULL OR o.outcome = 'EXEMPTED'))))
       OR (OLD.status IN ('APPROVED', 'EXPIRED') AND (NEW.approved_by_id, NEW.approved_at, NEW.payment_due_at, NEW.obligation_id)
            IS DISTINCT FROM (OLD.approved_by_id, OLD.approved_at, OLD.payment_due_at, OLD.obligation_id))
       -- An approved or expired request is cancelled only together with its obligation, while no payment settles it.
       OR (OLD.status IN ('APPROVED', 'EXPIRED') AND NEW.status = 'CANCELLED' AND (NOT EXISTS (SELECT 1 FROM billing.obligation o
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
    -- DOZ-07 and DOZ-08: the first permit of an approved request, or of an expired one whose payment was collected in
    -- time and only recorded later, as entered, issued by staff of the issuer. An ON_DATE
    -- permit starts at midnight of its first day, an AT_ISSUE one when it is issued.
    IF (request.status = 'APPROVED' OR (request.status = 'EXPIRED' AND EXISTS (SELECT 1 FROM billing.payment p
            JOIN billing.obligation o ON o.id = p.obligation_id
            WHERE o.id = request.obligation_id AND p.reversed_at IS NULL AND p.collected_on <= o.due_date))) IS NOT TRUE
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

-- What the angler reads now covers their requests as well as their permits: the product version, its areas and the
-- association, also once the product is no longer offered.
CREATE OR REPLACE FUNCTION permits.angler_version(target uuid) RETURNS boolean
LANGUAGE sql STABLE SECURITY DEFINER SET search_path = pg_catalog AS $$
    SELECT EXISTS (SELECT 1 FROM permits.permit p WHERE p.person_id = people.angler_person() AND p.product_version_id = target)
        OR EXISTS (SELECT 1 FROM permits.permit_request q WHERE q.person_id = people.angler_person() AND q.product_version_id = target)
$$;
CREATE OR REPLACE FUNCTION permits.angler_issuer(target uuid) RETURNS boolean
LANGUAGE sql STABLE SECURITY DEFINER SET search_path = pg_catalog AS $$
    SELECT EXISTS (SELECT 1 FROM permits.permit p WHERE p.person_id = people.angler_person() AND p.organization_id = target)
        OR EXISTS (SELECT 1 FROM permits.permit_request q WHERE q.person_id = people.angler_person() AND q.organization_id = target)
$$;
CREATE OR REPLACE FUNCTION permits.angler_area(target uuid) RETURNS boolean
LANGUAGE sql STABLE SECURITY DEFINER SET search_path = pg_catalog AS $$
    SELECT EXISTS (SELECT 1 FROM permits.permit p JOIN permits.product_version_area va ON va.version_id = p.product_version_id
            WHERE p.person_id = people.angler_person() AND va.area_id = target)
        OR EXISTS (SELECT 1 FROM permits.permit_request q JOIN permits.product_version_area va ON va.version_id = q.product_version_id
            WHERE q.person_id = people.angler_person() AND va.area_id = target)
$$;
CREATE FUNCTION permits.angler_product(target uuid) RETURNS boolean
LANGUAGE sql STABLE SECURITY DEFINER SET search_path = pg_catalog AS $$
    SELECT EXISTS (SELECT 1 FROM permits.product_version v WHERE v.product_id = target AND permits.angler_version(v.id))
$$;

-- The angler's own obligations and payments.
CREATE FUNCTION billing.angler_obligation(target uuid) RETURNS boolean
LANGUAGE sql STABLE SECURITY DEFINER SET search_path = pg_catalog AS $$
    SELECT EXISTS (SELECT 1 FROM billing.obligation o WHERE o.id = target AND o.person_id = people.angler_person())
$$;
CREATE FUNCTION billing.angler_payment(target uuid) RETURNS boolean
LANGUAGE sql STABLE SECURITY DEFINER SET search_path = pg_catalog AS $$
    SELECT EXISTS (SELECT 1 FROM billing.payment p WHERE p.id = target AND billing.angler_obligation(p.obligation_id))
$$;

-- The angler role that sent or withdrew a request at the association of the staff, or introduced a person to it, and
-- the account that holds the role.
CREATE FUNCTION permits.staff_reads_angler_role(target uuid) RETURNS boolean
LANGUAGE sql STABLE SECURITY DEFINER SET search_path = pg_catalog AS $$
    SELECT EXISTS (SELECT 1 FROM access.operational_context() c WHERE c.role IN ('ASSOCIATION_ADMIN', 'OPERATOR')
        AND (EXISTS (SELECT 1 FROM permits.permit_request q WHERE q.submitted_by_id = target AND q.organization_id = c.organization_id)
            OR EXISTS (SELECT 1 FROM permits.permit_request q WHERE q.closed_by_id = target AND q.organization_id = c.organization_id)
            OR EXISTS (SELECT 1 FROM people.person_registration g WHERE g.registered_by_id = target AND g.organization_id = c.organization_id)))
$$;
CREATE FUNCTION permits.staff_reads_angler_user(target uuid) RETURNS boolean
LANGUAGE sql STABLE SECURITY DEFINER SET search_path = pg_catalog AS $$
    SELECT EXISTS (SELECT 1 FROM access.role_assignment r WHERE r.user_id = target AND r.role = 'ANGLER'
        AND permits.staff_reads_angler_role(r.id))
$$;
CREATE INDEX ix_registration_author ON people.person_registration(registered_by_id);

REVOKE ALL ON FUNCTION people.angler_author(uuid, uuid), billing.obligation_unsettled(uuid), permits.expiry_worker(),
    permits.angler_product(uuid), billing.angler_obligation(uuid), billing.angler_payment(uuid),
    permits.staff_reads_angler_role(uuid), permits.staff_reads_angler_user(uuid) FROM PUBLIC;
GRANT EXECUTE ON FUNCTION people.angler_author(uuid, uuid), billing.obligation_unsettled(uuid), permits.expiry_worker(),
    permits.angler_product(uuid), billing.angler_obligation(uuid), billing.angler_payment(uuid),
    permits.staff_reads_angler_role(uuid), permits.staff_reads_angler_user(uuid) TO ribolov_app;

-- The first request to an association introduces the person to it.
CREATE POLICY registration_angler_read ON people.person_registration FOR SELECT TO ribolov_app
USING (person_id = people.angler_person());
CREATE POLICY registration_angler_insert ON people.person_registration FOR INSERT TO ribolov_app
WITH CHECK (person_id = people.angler_person() AND people.angler_author(registered_by_id, person_id)
    AND organizations.site_association(organization_id));
CREATE POLICY person_event_angler_insert ON people.person_event FOR INSERT TO ribolov_app
WITH CHECK (action = 'SELF_REGISTERED' AND person_id = people.angler_person() AND people.angler_author(actor_id, person_id)
    AND EXISTS (SELECT 1 FROM people.person_registration g WHERE g.person_id = person_event.person_id
        AND g.organization_id = person_event.organization_id AND g.registered_by_id = person_event.actor_id));

-- The angler's requests, and what decides whether one can be granted: memberships, obligations and their settlement.
CREATE POLICY request_angler_read ON permits.permit_request FOR SELECT TO ribolov_app
USING (person_id = people.angler_person());
CREATE POLICY request_angler_insert ON permits.permit_request FOR INSERT TO ribolov_app
WITH CHECK (channel = 'PORTAL' AND person_id = people.angler_person() AND people.angler_author(submitted_by_id, person_id));
CREATE POLICY request_angler_withdraw ON permits.permit_request FOR UPDATE TO ribolov_app
USING (channel = 'PORTAL' AND status = 'SUBMITTED' AND person_id = people.angler_person())
WITH CHECK (channel = 'PORTAL' AND status = 'CANCELLED' AND person_id = people.angler_person()
    AND people.angler_author(closed_by_id, person_id));
CREATE POLICY membership_angler_read ON membership.membership FOR SELECT TO ribolov_app
USING (person_id = people.angler_person());
CREATE POLICY obligation_angler_read ON billing.obligation FOR SELECT TO ribolov_app
USING (person_id = people.angler_person());
CREATE POLICY payment_angler_read ON billing.payment FOR SELECT TO ribolov_app
USING (billing.angler_obligation(obligation_id));
CREATE POLICY refund_angler_read ON billing.refund FOR SELECT TO ribolov_app
USING (billing.angler_payment(payment_id));

-- The offer from which the angler chooses, the same as on the public site of an association.
CREATE POLICY product_angler_read ON permits.permit_product FOR SELECT TO ribolov_app
USING (people.angler_person() IS NOT NULL
    AND (permits.angler_product(id) OR (retired_at IS NULL AND organizations.site_association(organization_id))));
CREATE POLICY version_angler_offer ON permits.product_version FOR SELECT TO ribolov_app
USING (people.angler_person() IS NOT NULL AND permits.site_version(id));
CREATE POLICY version_area_angler_offer ON permits.product_version_area FOR SELECT TO ribolov_app
USING (people.angler_person() IS NOT NULL AND permits.site_version(version_id));
CREATE POLICY area_angler_offer ON waters.fishing_area FOR SELECT TO ribolov_app
USING (people.angler_person() IS NOT NULL AND waters.site_area(id));
CREATE POLICY organization_angler_offer ON organizations.organization FOR SELECT TO ribolov_app
USING (type = 'ASSOCIATION' AND status = 'ACTIVE' AND people.angler_person() IS NOT NULL);
CREATE POLICY ban_angler_offer ON rules.fishing_ban FOR SELECT TO ribolov_app
USING (people.angler_person() IS NOT NULL AND (lifted_at IS NULL OR lifted_at > CURRENT_TIMESTAMP)
    AND (ends_at IS NULL OR ends_at > CURRENT_TIMESTAMP) AND organizations.site_association(organization_id));
CREATE POLICY jurisdiction_angler_offer ON waters.area_jurisdiction FOR SELECT TO ribolov_app
USING (people.angler_person() IS NOT NULL AND (valid_until IS NULL OR valid_until > CURRENT_TIMESTAMP)
    AND organizations.site_association(organization_id));

-- Staff see who sent a request through the portal.
CREATE POLICY angler_role_staff_read ON access.role_assignment FOR SELECT TO ribolov_app
USING (role = 'ANGLER' AND permits.staff_reads_angler_role(id));
CREATE POLICY angler_user_staff_read ON access.application_user FOR SELECT TO ribolov_app
USING (permits.staff_reads_angler_user(id));

-- The expiry job reads and changes only approved requests whose payment is overdue. The row stays readable once it has
-- expired, which an update requires.
CREATE POLICY request_expiry_read ON permits.permit_request FOR SELECT TO ribolov_app
USING (permits.expiry_worker() AND status IN ('APPROVED', 'EXPIRED') AND payment_due_at <= CURRENT_TIMESTAMP
    AND billing.obligation_unsettled(obligation_id));
CREATE POLICY request_expiry_update ON permits.permit_request FOR UPDATE TO ribolov_app
USING (permits.expiry_worker() AND status = 'APPROVED' AND payment_due_at <= CURRENT_TIMESTAMP
    AND billing.obligation_unsettled(obligation_id))
WITH CHECK (permits.expiry_worker() AND status = 'EXPIRED');
