-- The price of a membership is the one in force on the first day of its period or, when the category had no price
-- yet, the first one introduced during the period: an association that sets its first price in December can still
-- enrol members for the current year.
CREATE OR REPLACE FUNCTION membership.check_membership() RETURNS trigger
LANGUAGE plpgsql SECURITY DEFINER SET search_path = pg_catalog AS $$
BEGIN
    IF TG_OP = 'INSERT' THEN
        -- Waits for a correction of the price that is in progress, and blocks one until this request is written.
        PERFORM 1 FROM membership.membership_fee f WHERE f.id = NEW.fee_id FOR SHARE;
        -- The category, the price list version and the author belong to the same association, the
        -- association keeps the person, and the price is the one in force on the first day or, without one, the first
        -- one introduced during the period.
        IF NOT EXISTS (SELECT 1 FROM membership.membership_category c
                JOIN membership.membership_fee f ON f.category_id = c.id
                JOIN access.role_assignment r ON r.organization_id = c.organization_id
                JOIN people.person_registration g ON g.organization_id = c.organization_id
                WHERE c.id = NEW.category_id AND c.organization_id = NEW.organization_id AND f.id = NEW.fee_id
                  AND r.id = NEW.requested_by_id AND r.role IN ('ASSOCIATION_ADMIN', 'OPERATOR')
                  AND g.person_id = NEW.person_id
                  AND ((f.valid_from <= NEW.start_date
                        AND NOT EXISTS (SELECT 1 FROM membership.membership_fee n WHERE n.category_id = c.id
                            AND n.valid_from > f.valid_from AND n.valid_from <= NEW.start_date))
                    OR (f.valid_from > NEW.start_date AND f.valid_from < NEW.end_date
                        AND NOT EXISTS (SELECT 1 FROM membership.membership_fee n WHERE n.category_id = c.id
                            AND n.valid_from < f.valid_from)))) THEN
            RAISE EXCEPTION 'Membership does not match its association, person or price list' USING ERRCODE = '23514';
        END IF;
        IF session_user = 'ribolov_app' AND NEW.status <> 'REQUESTED' THEN
            RAISE EXCEPTION 'A membership starts as a request' USING ERRCODE = '42501';
        END IF;
    ELSIF session_user = 'ribolov_app' AND NEW.status IS DISTINCT FROM OLD.status THEN
        -- Staff decide on a request; only the administrator changes an approved membership.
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
