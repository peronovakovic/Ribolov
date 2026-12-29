-- CLA-01. The author of a request may be the angler. The association still decides on admission.
ALTER TABLE membership.membership ADD COLUMN from_portal boolean NOT NULL DEFAULT false;
CREATE UNIQUE INDEX uq_angler_membership_request ON membership.membership(person_id, organization_id, start_date)
    WHERE from_portal AND status = 'REQUESTED';
CREATE INDEX ix_membership_applicant ON membership.membership(requested_by_id, organization_id) WHERE from_portal;

-- Keep the price rule of V031. A portal request is for a whole season and carries no document numbers.
CREATE OR REPLACE FUNCTION membership.check_membership() RETURNS trigger
LANGUAGE plpgsql SECURITY DEFINER SET search_path = pg_catalog AS $$
BEGIN
    IF TG_OP = 'INSERT' THEN
        PERFORM 1 FROM membership.membership_fee f WHERE f.id = NEW.fee_id FOR SHARE;
        IF NOT EXISTS (SELECT 1 FROM membership.membership_category c
                JOIN membership.membership_fee f ON f.category_id = c.id
                JOIN people.person_registration g ON g.organization_id = c.organization_id
                WHERE c.id = NEW.category_id AND c.organization_id = NEW.organization_id AND f.id = NEW.fee_id
                  AND g.person_id = NEW.person_id
                  AND ((f.valid_from <= NEW.start_date
                        AND NOT EXISTS (SELECT 1 FROM membership.membership_fee n WHERE n.category_id = c.id
                            AND n.valid_from > f.valid_from AND n.valid_from <= NEW.start_date))
                    OR (f.valid_from > NEW.start_date AND f.valid_from < NEW.end_date
                        AND NOT EXISTS (SELECT 1 FROM membership.membership_fee n WHERE n.category_id = c.id
                            AND n.valid_from < f.valid_from)))) THEN
            RAISE EXCEPTION 'Membership does not match its association, person or price list' USING ERRCODE = '23514';
        END IF;
        IF NEW.from_portal THEN
            IF NOT people.angler_author(NEW.requested_by_id, NEW.person_id)
                    OR NOT membership.site_category(NEW.category_id)
                    OR NEW.national_id IS NOT NULL OR NEW.identity_card_number IS NOT NULL
                    OR NEW.start_date NOT IN (date_trunc('year', CURRENT_TIMESTAMP AT TIME ZONE 'Europe/Sarajevo')::date,
                        (date_trunc('year', CURRENT_TIMESTAMP AT TIME ZONE 'Europe/Sarajevo') + interval '1 year')::date)
                    OR NEW.end_date <> (NEW.start_date + interval '1 year')::date
                    OR EXISTS (SELECT 1 FROM membership.membership m WHERE m.person_id = NEW.person_id
                        AND m.organization_id = NEW.organization_id AND m.status IN ('REQUESTED', 'APPROVED', 'SUSPENDED')
                        AND m.start_date < NEW.end_date AND m.end_date > NEW.start_date) THEN
                RAISE EXCEPTION 'Invalid angler membership request' USING ERRCODE = '23514';
            END IF;
        ELSIF NOT EXISTS (SELECT 1 FROM access.role_assignment r WHERE r.organization_id = NEW.organization_id
                    AND r.id = NEW.requested_by_id AND r.role IN ('ASSOCIATION_ADMIN', 'OPERATOR')) THEN
            RAISE EXCEPTION 'Invalid membership author' USING ERRCODE = '23514';
        END IF;
        IF session_user = 'ribolov_app' AND NEW.status <> 'REQUESTED' THEN
            RAISE EXCEPTION 'A membership starts as a request' USING ERRCODE = '42501';
        END IF;
    ELSIF session_user = 'ribolov_app' AND NEW.status IS DISTINCT FROM OLD.status THEN
        IF NOT ((OLD.status = 'REQUESTED' AND NEW.status IN ('APPROVED', 'REJECTED', 'CANCELLED'))
                OR (OLD.status = 'APPROVED' AND NEW.status IN ('SUSPENDED', 'TERMINATED'))
                OR (OLD.status = 'SUSPENDED' AND NEW.status IN ('APPROVED', 'TERMINATED')))
           OR (OLD.status <> 'REQUESTED' AND NOT EXISTS (SELECT 1 FROM access.operational_context() c
                WHERE c.role = 'ASSOCIATION_ADMIN' AND c.organization_id = OLD.organization_id)) THEN
            RAISE EXCEPTION 'Invalid membership status change' USING ERRCODE = '42501';
        END IF;
    END IF;
    RETURN NEW;
END $$;

-- V034 already limits membership, obligation and payment reads to the angler's own person.
-- Keep historical names and the exact price of their memberships after retirement, too.
CREATE POLICY category_angler_read ON membership.membership_category FOR SELECT TO ribolov_app
USING (people.angler_person() IS NOT NULL AND (membership.site_category(id) OR EXISTS
    (SELECT 1 FROM membership.membership m WHERE m.person_id = people.angler_person() AND m.category_id = membership_category.id)));
CREATE POLICY fee_angler_read ON membership.membership_fee FOR SELECT TO ribolov_app
USING (people.angler_person() IS NOT NULL AND (membership.site_category(category_id) OR EXISTS
    (SELECT 1 FROM membership.membership m WHERE m.person_id = people.angler_person() AND m.fee_id = membership_fee.id)));
CREATE POLICY organization_angler_membership ON organizations.organization FOR SELECT TO ribolov_app
USING (EXISTS (SELECT 1 FROM membership.membership m WHERE m.person_id = people.angler_person() AND m.organization_id = organization.id));

CREATE POLICY membership_angler_insert ON membership.membership FOR INSERT TO ribolov_app
WITH CHECK (from_portal AND status = 'REQUESTED' AND person_id = people.angler_person()
    AND people.angler_author(requested_by_id, person_id));
CREATE POLICY membership_angler_withdraw ON membership.membership FOR UPDATE TO ribolov_app
USING (from_portal AND status = 'REQUESTED' AND person_id = people.angler_person() AND people.angler_author(requested_by_id, person_id))
WITH CHECK (from_portal AND status = 'CANCELLED' AND person_id = people.angler_person() AND people.angler_author(requested_by_id, person_id));
CREATE POLICY event_angler_insert ON membership.membership_event FOR INSERT TO ribolov_app
WITH CHECK (category_id IS NULL AND fee_id IS NULL AND previous_amount IS NULL AND EXISTS (
    SELECT 1 FROM membership.membership m WHERE m.id = membership_event.membership_id AND m.from_portal
        AND m.organization_id = membership_event.organization_id AND m.requested_by_id = membership_event.actor_id
        AND m.person_id = people.angler_person() AND people.angler_author(membership_event.actor_id, m.person_id)
        AND m.status = membership_event.new_status
        AND ((membership_event.action = 'MEMBERSHIP_REQUESTED' AND membership_event.previous_status IS NULL AND m.status = 'REQUESTED')
             OR (membership_event.action = 'MEMBERSHIP_STATUS_CHANGED' AND membership_event.previous_status = 'REQUESTED' AND m.status = 'CANCELLED'))));

-- Staff join the author in the membership record, even if a different person originally registered this member.
CREATE FUNCTION membership.staff_reads_applicant(target_role uuid, target_user uuid) RETURNS boolean
LANGUAGE sql STABLE SECURITY DEFINER SET search_path = pg_catalog AS $$
    SELECT EXISTS (SELECT 1 FROM access.operational_context() c
        JOIN membership.membership m ON m.organization_id = c.organization_id AND m.from_portal
        JOIN access.role_assignment r ON m.requested_by_id = r.id AND r.role = 'ANGLER'
        WHERE c.role IN ('ASSOCIATION_ADMIN', 'OPERATOR') AND (r.id = target_role OR r.user_id = target_user))
$$;
REVOKE ALL ON FUNCTION membership.staff_reads_applicant(uuid, uuid) FROM PUBLIC;
GRANT EXECUTE ON FUNCTION membership.staff_reads_applicant(uuid, uuid) TO ribolov_app;
CREATE POLICY membership_applicant_role ON access.role_assignment FOR SELECT TO ribolov_app
USING (role = 'ANGLER' AND membership.staff_reads_applicant(id, NULL));
CREATE POLICY membership_applicant_user ON access.application_user FOR SELECT TO ribolov_app
USING (membership.staff_reads_applicant(NULL, id));
