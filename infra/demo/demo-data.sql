-- Synthetic demo data for a probe installation: an association with its staff and warden, three areas, permit products,
-- people, members of the current year with the yearly fee paid or not, and permits of today in every state a warden meets. Run with the migration owner, never the application
-- account, through infra/demo/seed-demo.sh, which creates the Keycloak accounts and passes their subjects.
-- psql variables: issuer, system_admin_subject, admin_subject, operator_subject, warden_subject, angler_subject.
--
-- The first run creates the association and its data. Every run issues the permits of today again, because permits
-- are only ever issued now and the earlier ones expire; a permit that is still valid is kept and not issued twice.
-- The data goes through the same triggers as the application, so it obeys the same rules.
\set ON_ERROR_STOP on
\set QUIET on
BEGIN;
SELECT pg_advisory_xact_lock(720231101) AS locked \gset demo_
SELECT set_config('demo.issuer', :'issuer', true) AS issuer,
       set_config('demo.system_admin_subject', :'system_admin_subject', true) AS system_admin,
       set_config('demo.admin_subject', :'admin_subject', true) AS admin,
       set_config('demo.operator_subject', :'operator_subject', true) AS operator,
       set_config('demo.warden_subject', :'warden_subject', true) AS warden,
       set_config('demo.angler_subject', :'angler_subject', true) AS angler \gset demo_

CREATE TEMP TABLE demo_ref(key text PRIMARY KEY, id uuid NOT NULL) ON COMMIT DROP;

CREATE FUNCTION pg_temp.ref(name text) RETURNS uuid LANGUAGE sql STABLE AS $$
    SELECT id FROM demo_ref WHERE key = name
$$;

CREATE FUNCTION pg_temp.today() RETURNS date LANGUAGE sql STABLE AS $$
    SELECT (now() AT TIME ZONE 'Europe/Sarajevo')::date
$$;

-- As Person.normalize does it for names in Latin script: lower case, without diacritics, words split by one space.
CREATE FUNCTION pg_temp.normalized(name text) RETURNS text LANGUAGE sql IMMUTABLE AS $$
    SELECT btrim(regexp_replace(translate(lower(btrim(name)), 'čćžšđáàâäéèêëíìîïóòôöúùûü', 'cczsdaaaaeeeeiiiioooouuuu'),
                                '[^a-z0-9]+', ' ', 'g'))
$$;

CREATE FUNCTION pg_temp.user_assignment(ref_key text, account_subject text, account_name text, account_role text,
                                        organization uuid) RETURNS uuid LANGUAGE plpgsql AS $$
DECLARE account uuid; assignment uuid;
BEGIN
    IF length(btrim(coalesce(account_subject, ''))) = 0 THEN RAISE EXCEPTION 'The subject of % is missing', ref_key; END IF;
    INSERT INTO access.application_user AS u (id, issuer, subject, display_name, active)
    VALUES (gen_random_uuid(), current_setting('demo.issuer'), account_subject, account_name, true)
    ON CONFLICT ON CONSTRAINT uq_user_identity DO UPDATE SET display_name = EXCLUDED.display_name
    RETURNING u.id INTO account;
    SELECT r.id INTO assignment FROM access.role_assignment r
    WHERE r.user_id = account AND r.organization_id IS NOT DISTINCT FROM organization AND r.role = account_role
      AND r.revoked_at IS NULL AND (r.valid_until IS NULL OR r.valid_until > now());
    IF assignment IS NULL THEN
        INSERT INTO access.role_assignment(id, user_id, organization_id, role, valid_from)
        VALUES (gen_random_uuid(), account, organization, account_role, now())
        RETURNING id INTO assignment;
    END IF;
    INSERT INTO demo_ref VALUES (ref_key, assignment);
    RETURN assignment;
END $$;

-- An account with the angler role, linked to a person of the association as an accepted invitation links it (OSO-07),
-- so that the portal shows that person's permits and the profile their membership. An existing link of either side is
-- kept.
CREATE FUNCTION pg_temp.angler(ref_key text, account_subject text, account_name text) RETURNS void LANGUAGE plpgsql AS $$
DECLARE account uuid; holder uuid := pg_temp.ref(ref_key);
BEGIN
    IF length(btrim(coalesce(account_subject, ''))) = 0 THEN RAISE EXCEPTION 'The subject of the angler is missing'; END IF;
    INSERT INTO access.application_user AS u (id, issuer, subject, display_name, active)
    VALUES (gen_random_uuid(), current_setting('demo.issuer'), account_subject, account_name, true)
    ON CONFLICT ON CONSTRAINT uq_user_identity DO UPDATE SET display_name = EXCLUDED.display_name
    RETURNING u.id INTO account;
    IF NOT EXISTS (SELECT 1 FROM access.role_assignment r WHERE r.user_id = account AND r.role = 'ANGLER'
                   AND r.revoked_at IS NULL AND (r.valid_until IS NULL OR r.valid_until > now())) THEN
        INSERT INTO access.role_assignment(id, user_id, organization_id, role, valid_from)
        VALUES (gen_random_uuid(), account, NULL, 'ANGLER', now());
    END IF;
    IF EXISTS (SELECT 1 FROM people.person_account a WHERE a.user_id = account AND a.ended_at IS NULL) THEN RETURN; END IF;
    IF EXISTS (SELECT 1 FROM people.person_account a WHERE a.person_id = holder AND a.ended_at IS NULL) THEN
        RAISE NOTICE 'Preskočeno: osoba za nalog % već ima povezan drugi nalog.', account_name;
        RETURN;
    END IF;
    INSERT INTO people.person_account(id, person_id, user_id, linked_at) VALUES (gen_random_uuid(), holder, account, now());
END $$;

CREATE FUNCTION pg_temp.area(ref_key text, area_name text, organization uuid) RETURNS uuid LANGUAGE plpgsql AS $$
DECLARE found uuid;
BEGIN
    SELECT a.id INTO found FROM waters.fishing_area a WHERE a.name = area_name;
    IF found IS NULL THEN
        INSERT INTO waters.fishing_area(id, name) VALUES (gen_random_uuid(), area_name) RETURNING id INTO found;
    END IF;
    IF NOT EXISTS (SELECT 1 FROM waters.area_jurisdiction j WHERE j.area_id = found AND j.organization_id = organization) THEN
        INSERT INTO waters.area_jurisdiction(id, area_id, organization_id, valid_from, basis)
        VALUES (gen_random_uuid(), found, organization, date_trunc('year', now()), 'Demo: izmišljen ugovor o upravljanju vodama');
    END IF;
    INSERT INTO demo_ref VALUES (ref_key, found);
    RETURN found;
END $$;

-- A published product version that is offered from today, covering the given areas.
CREATE FUNCTION pg_temp.product(ref_key text, product_name text, offer_duration text, offer_days integer, offer_price numeric,
                                exemption text, areas text[]) RETURNS uuid LANGUAGE plpgsql AS $$
DECLARE organization uuid := pg_temp.ref('organization'); administrator uuid := pg_temp.ref('admin');
        product uuid; found uuid; area text;
BEGIN
    SELECT v.id INTO found FROM permits.product_version v JOIN permits.permit_product p ON p.id = v.product_id
    WHERE p.organization_id = organization AND v.name = product_name AND v.published_at IS NOT NULL AND p.retired_at IS NULL
    ORDER BY v.valid_from DESC LIMIT 1;
    IF found IS NULL THEN
        INSERT INTO permits.permit_product(id, organization_id, created_by_id, created_at)
        VALUES (gen_random_uuid(), organization, administrator, now()) RETURNING id INTO product;
        INSERT INTO permits.product_version(id, product_id, name, purpose, membership_required, price, exemption_basis, duration,
                                            max_days, valid_from, terms, created_by_id, created_at)
        VALUES (gen_random_uuid(), product, product_name, 'STANDARD', false, offer_price, exemption, offer_duration, offer_days,
                pg_temp.today(), 'Ribolov po pravilniku o sportskom ribolovu, uz lični dokument. Demo uslovi, izmišljeni.',
                administrator, now())
        RETURNING id INTO found;
        FOREACH area IN ARRAY areas LOOP
            INSERT INTO permits.product_version_area(version_id, area_id) VALUES (found, pg_temp.ref(area));
        END LOOP;
        UPDATE permits.product_version SET published_at = now(), published_by_id = administrator WHERE id = found;
    END IF;
    INSERT INTO demo_ref VALUES (ref_key, found);
    RETURN found;
END $$;

-- A person kept by the association, recorded by the operator, with a checked identity unless said otherwise.
CREATE FUNCTION pg_temp.person(ref_key text, given text, family text, born date, verified boolean) RETURNS uuid
LANGUAGE plpgsql AS $$
DECLARE organization uuid := pg_temp.ref('organization'); operator uuid := pg_temp.ref('operator');
        found uuid; check_id uuid;
BEGIN
    SELECT s.id INTO found FROM people.person s JOIN people.person_registration g ON g.person_id = s.id
    WHERE g.organization_id = organization AND s.birth_date = born AND s.first_name = given
      AND (s.last_name = family OR s.last_name LIKE family || ' %');
    IF found IS NULL THEN
        INSERT INTO people.person(id, first_name, last_name, normalized_name, birth_date, residence_country, identity_status)
        VALUES (gen_random_uuid(), given, family, pg_temp.normalized(given || ' ' || family), born, 'BA',
                CASE WHEN verified THEN 'VERIFIED' ELSE 'UNVERIFIED' END)
        RETURNING id INTO found;
        INSERT INTO people.person_registration(id, person_id, organization_id, registered_by_id, registered_at)
        VALUES (gen_random_uuid(), found, organization, operator, now());
        INSERT INTO people.person_event(id, occurred_at, actor_id, organization_id, person_id, action)
        VALUES (gen_random_uuid(), now(), operator, organization, found, 'PERSON_REGISTERED');
        IF verified THEN
            INSERT INTO people.identity_verification(id, person_id, verified_by_id, method, verified_at)
            VALUES (gen_random_uuid(), found, operator, 'ID_CARD', now()) RETURNING id INTO check_id;
            INSERT INTO people.person_event(id, occurred_at, actor_id, organization_id, person_id, verification_id, action)
            VALUES (gen_random_uuid(), now(), operator, organization, found, check_id, 'IDENTITY_VERIFIED');
        END IF;
    END IF;
    INSERT INTO demo_ref VALUES (ref_key, found);
    RETURN found;
END $$;

-- The membership category with the price that applies on the given day, set by the administrator from that day when
-- the category has none yet. An existing category of the same name is kept with its prices.
CREATE FUNCTION pg_temp.category(ref_key text, category_name text, price numeric, from_day date) RETURNS uuid
LANGUAGE plpgsql AS $$
DECLARE organization uuid := pg_temp.ref('organization'); administrator uuid := pg_temp.ref('admin'); found uuid; fee uuid;
BEGIN
    SELECT c.id INTO found FROM membership.membership_category c
    WHERE c.organization_id = organization AND lower(c.name) = lower(category_name) AND c.retired_at IS NULL;
    IF found IS NULL THEN
        INSERT INTO membership.membership_category(id, organization_id, name) VALUES (gen_random_uuid(), organization, category_name)
        RETURNING id INTO found;
        INSERT INTO membership.membership_event(id, occurred_at, actor_id, organization_id, category_id, action)
        VALUES (gen_random_uuid(), now(), administrator, organization, found, 'CATEGORY_CREATED');
    END IF;
    IF NOT EXISTS (SELECT 1 FROM membership.membership_fee f WHERE f.category_id = found AND f.valid_from <= from_day) THEN
        INSERT INTO membership.membership_fee(id, category_id, valid_from, amount, created_by_id, created_at)
        VALUES (gen_random_uuid(), found, from_day, price, administrator, now()) RETURNING id INTO fee;
        INSERT INTO membership.membership_event(id, occurred_at, actor_id, organization_id, category_id, fee_id, action)
        VALUES (gen_random_uuid(), now(), administrator, organization, found, fee, 'FEE_SET');
    END IF;
    INSERT INTO demo_ref VALUES (ref_key, found);
    RETURN found;
END $$;

-- An approved yearly membership of the current calendar year, with the member's JMBG and identity card number and the
-- membership fee it owes, paid in cash when paid is true. A person who is already a member this year is left as is.
CREATE FUNCTION pg_temp.member(person_key text, category_key text, jmbg text, card text, paid boolean) RETURNS void
LANGUAGE plpgsql AS $$
DECLARE organization uuid := pg_temp.ref('organization'); operator uuid := pg_temp.ref('operator');
        administrator uuid := pg_temp.ref('admin'); holder uuid := pg_temp.ref(person_key);
        first_day date := date_trunc('year', pg_temp.today())::date; fee membership.membership_fee%ROWTYPE;
        joined uuid := gen_random_uuid(); obligation uuid := gen_random_uuid();
BEGIN
    IF EXISTS (SELECT 1 FROM membership.membership m WHERE m.person_id = holder AND m.organization_id = organization
               AND m.status IN ('APPROVED', 'SUSPENDED') AND m.start_date < (first_day + interval '1 year')::date
               AND m.end_date > first_day) THEN
        RETURN;
    END IF;
    SELECT * INTO fee FROM membership.membership_fee f WHERE f.category_id = pg_temp.ref(category_key) AND f.valid_from <= first_day
    ORDER BY f.valid_from DESC LIMIT 1;
    -- Requested by the operator and approved by the administrator, as Članstvo does it.
    INSERT INTO membership.membership(id, person_id, organization_id, category_id, fee_id, start_date, end_date, status,
                                      requested_by_id, requested_at, decided_at, national_id, identity_card_number)
    VALUES (joined, holder, organization, fee.category_id, fee.id, first_day, (first_day + interval '1 year')::date, 'APPROVED',
            operator, now(), now(), jmbg, card);
    INSERT INTO membership.association_member(id, registration_id)
    SELECT gen_random_uuid(), g.id FROM people.person_registration g
    WHERE g.person_id = holder AND g.organization_id = organization
    ON CONFLICT (registration_id) DO NOTHING;
    INSERT INTO membership.membership_event(id, occurred_at, actor_id, organization_id, membership_id, action, new_status)
    VALUES (gen_random_uuid(), now(), operator, organization, joined, 'MEMBERSHIP_REQUESTED', 'REQUESTED');
    INSERT INTO membership.membership_event(id, occurred_at, actor_id, organization_id, membership_id, action,
                                            previous_status, new_status)
    VALUES (gen_random_uuid(), now(), administrator, organization, joined, 'MEMBERSHIP_STATUS_CHANGED', 'REQUESTED', 'APPROVED');
    -- As Obligation: due on the first day of the membership, or on the day of approval when that is later.
    INSERT INTO billing.obligation(id, organization_id, kind, person_id, membership_id, amount, created_at, due_date)
    VALUES (obligation, organization, 'MEMBERSHIP_FEE', holder, joined, fee.amount, now(), greatest(first_day, pg_temp.today()));
    IF paid THEN
        INSERT INTO billing.payment(id, organization_id, obligation_id, method, amount, collected_on, reference, operation_key,
                                    recorded_by_id, recorded_at)
        VALUES (gen_random_uuid(), organization, obligation, 'CASH', fee.amount, pg_temp.today(),
                'DEMO-C-' || upper(substr(replace(gen_random_uuid()::text, '-', ''), 1, 8)), gen_random_uuid(), operator, now());
    END IF;
END $$;

-- The next permit number of the year of issue, from the same counter the application uses.
CREATE FUNCTION pg_temp.next_number() RETURNS text LANGUAGE plpgsql AS $$
DECLARE issue_year integer := extract(year FROM now() AT TIME ZONE 'Europe/Sarajevo'); issued integer;
BEGIN
    INSERT INTO permits.permit_number(calendar_year, last_number) VALUES (issue_year, 0) ON CONFLICT (calendar_year) DO NOTHING;
    UPDATE permits.permit_number SET last_number = last_number + 1 WHERE calendar_year = issue_year RETURNING last_number INTO issued;
    RETURN issue_year || '-' || lpad(issued::text, 6, '0');
END $$;

-- A request entered, approved, paid and issued now, the way the counter does it in one visit. Returns the permit, or
-- NULL when the person already holds an unrevoked permit of the product for any of these days.
CREATE FUNCTION pg_temp.issue(holder_id uuid, offer_id uuid, from_day date, to_day date, method text) RETURNS uuid
LANGUAGE plpgsql AS $$
DECLARE organization uuid := pg_temp.ref('organization'); operator uuid := pg_temp.ref('operator');
        offer permits.product_version%ROWTYPE; holder people.person%ROWTYPE;
        mode text := CASE WHEN from_day = pg_temp.today() THEN 'AT_ISSUE' ELSE 'ON_DATE' END;
        starts timestamptz; ends timestamptz; due timestamptz;
        request uuid := gen_random_uuid(); obligation uuid := gen_random_uuid(); permit uuid := gen_random_uuid();
BEGIN
    SELECT * INTO offer FROM permits.product_version WHERE id = offer_id;
    SELECT * INTO holder FROM people.person WHERE id = holder_id;
    ends := (CASE offer.duration WHEN 'DAY' THEN from_day + 1 WHEN 'DATE_RANGE' THEN to_day + 1
             ELSE make_date(extract(year FROM from_day)::integer + 1, 1, 1) END)::timestamp AT TIME ZONE 'Europe/Sarajevo';
    starts := CASE mode WHEN 'ON_DATE' THEN from_day::timestamp AT TIME ZONE 'Europe/Sarajevo' ELSE now() END;
    IF EXISTS (SELECT 1 FROM permits.permit p WHERE p.person_id = holder_id AND p.product_id = offer.product_id
               AND p.revoked_at IS NULL AND tstzrange(p.starts_at, p.ends_at, '[)') && tstzrange(starts, ends, '[)')) THEN
        RAISE NOTICE 'Preskočeno: % % već ima dozvolu „%” za te dane.', holder.first_name, holder.last_name, offer.name;
        RETURN NULL;
    END IF;
    -- As PermitRequests.approve: paid within 48 hours and before a later start.
    due := least(now() + interval '48 hours', CASE mode WHEN 'ON_DATE' THEN starts ELSE ends END);
    INSERT INTO permits.permit_request(id, organization_id, person_id, product_version_id, start_mode, first_day, ends_at, amount,
                                       status, submitted_by_id, submitted_at)
    VALUES (request, organization, holder_id, offer_id, mode, from_day, ends, offer.price, 'SUBMITTED', operator, now());
    INSERT INTO billing.obligation(id, organization_id, person_id, kind, amount, created_at, due_date,
                                   outcome, decided_at, decided_by_id, decision_reason)
    VALUES (obligation, organization, holder_id, 'PERMIT', offer.price, now(),
            ((due - interval '1 microsecond') AT TIME ZONE 'Europe/Sarajevo')::date,
            CASE WHEN offer.price = 0 THEN 'EXEMPTED' END, CASE WHEN offer.price = 0 THEN now() END,
            CASE WHEN offer.price = 0 THEN operator END, CASE WHEN offer.price = 0 THEN offer.exemption_basis END);
    UPDATE permits.permit_request r SET status = 'APPROVED', approved_by_id = operator, approved_at = now(), payment_due_at = due,
                                        obligation_id = obligation, version = r.version + 1
    WHERE r.id = request;
    IF offer.price > 0 THEN
        INSERT INTO billing.payment(id, organization_id, obligation_id, method, amount, collected_on, reference, operation_key,
                                    recorded_by_id, recorded_at)
        VALUES (gen_random_uuid(), organization, obligation, method, offer.price, pg_temp.today(),
                CASE method WHEN 'CASH' THEN 'DEMO-U-' ELSE 'DEMO-IZV-' END
                    || upper(substr(replace(gen_random_uuid()::text, '-', ''), 1, 8)),
                gen_random_uuid(), operator, now());
    END IF;
    INSERT INTO permits.permit(id, number, request_id, organization_id, person_id, product_id, product_version_id,
                               holder_first_name, holder_last_name, starts_at, ends_at, amount, issued_by_id, issued_at)
    VALUES (permit, pg_temp.next_number(), request, organization, holder_id, offer.product_id, offer_id,
            holder.first_name, holder.last_name, starts, ends, offer.price, operator, now());
    UPDATE permits.permit_request r SET status = 'ISSUED', version = r.version + 1 WHERE r.id = request;
    RETURN permit;
END $$;

CREATE FUNCTION pg_temp.revoke(permit_id uuid, reason text) RETURNS void LANGUAGE sql AS $$
    UPDATE permits.permit SET revoked_at = now(), revoked_by_id = pg_temp.ref('admin'), revocation_reason = reason
    WHERE id = permit_id
$$;

-- DOZ-12: the holder's surname is corrected and the identity checked again, then the administrator replaces the permit.
CREATE FUNCTION pg_temp.replace(permit_id uuid, corrected_last text, reason text) RETURNS void LANGUAGE plpgsql AS $$
DECLARE organization uuid := pg_temp.ref('organization'); administrator uuid := pg_temp.ref('admin');
        operator uuid := pg_temp.ref('operator'); old permits.permit%ROWTYPE; holder people.person%ROWTYPE; check_id uuid;
BEGIN
    SELECT * INTO old FROM permits.permit WHERE id = permit_id;
    SELECT * INTO holder FROM people.person WHERE id = old.person_id;
    UPDATE people.person s SET last_name = corrected_last, normalized_name = pg_temp.normalized(s.first_name || ' ' || corrected_last),
                               identity_status = 'VERIFIED', version = s.version + 1
    WHERE s.id = holder.id;
    INSERT INTO people.person_event(id, occurred_at, actor_id, organization_id, person_id, action, reason,
                                    previous_first_name, previous_last_name)
    VALUES (gen_random_uuid(), now(), operator, organization, holder.id, 'PERSON_UPDATED',
            'Ispravka prezimena prema ličnoj karti (demo)', holder.first_name, holder.last_name);
    INSERT INTO people.identity_verification(id, person_id, verified_by_id, method, verified_at)
    VALUES (gen_random_uuid(), holder.id, operator, 'ID_CARD', now()) RETURNING id INTO check_id;
    INSERT INTO people.person_event(id, occurred_at, actor_id, organization_id, person_id, verification_id, action)
    VALUES (gen_random_uuid(), now(), operator, organization, holder.id, check_id, 'IDENTITY_VERIFIED');
    UPDATE permits.permit SET revoked_at = now(), revoked_by_id = administrator, revocation_reason = reason WHERE id = permit_id;
    INSERT INTO permits.permit(id, number, request_id, organization_id, person_id, product_id, product_version_id,
                               holder_first_name, holder_last_name, starts_at, ends_at, amount, issued_by_id, issued_at, replaces_id)
    VALUES (gen_random_uuid(), pg_temp.next_number(), old.request_id, old.organization_id, old.person_id, old.product_id,
            old.product_version_id, holder.first_name, corrected_last, greatest(old.starts_at, now()), old.ends_at, old.amount,
            administrator, now(), permit_id);
END $$;

-- The association, its staff and warden, areas, products and people: created once, found again on later runs.
DO $$
DECLARE organization uuid; federation uuid; warden uuid; area text;
BEGIN
    SELECT o.id INTO organization FROM organizations.organization o WHERE o.name = 'Demo udruženje Vrbas' AND o.type = 'ASSOCIATION';
    IF organization IS NULL THEN
        INSERT INTO organizations.organization(id, name, type, status, contact_email)
        VALUES (gen_random_uuid(), 'Demo udruženje Vrbas', 'ASSOCIATION', 'ACTIVE', 'demo@ribolov.local')
        RETURNING id INTO organization;
        SELECT o.id INTO federation FROM organizations.organization o
        WHERE o.type = 'FEDERATION' AND o.status = 'ACTIVE' ORDER BY o.name LIMIT 1;
        IF federation IS NOT NULL THEN
            INSERT INTO organizations.organization_affiliation(id, child_id, parent_id, valid_from)
            VALUES (gen_random_uuid(), organization, federation, now());
        END IF;
    END IF;
    INSERT INTO demo_ref VALUES ('organization', organization);

    -- More active associations, so that the web site and the association list of a post have several to choose from.
    -- They have no areas, products, staff or members; one with diacritics shows that the list filters without them.
    DECLARE other text; other_id uuid;
    BEGIN
        SELECT o.id INTO federation FROM organizations.organization o
        WHERE o.type = 'FEDERATION' AND o.status = 'ACTIVE' ORDER BY o.name LIMIT 1;
        FOREACH other IN ARRAY ARRAY['Una', 'Drina', 'Sana', 'Trebišnjica', 'Sutjeska'] LOOP
            IF NOT EXISTS (SELECT 1 FROM organizations.organization o WHERE o.name = 'Demo udruženje ' || other AND o.type = 'ASSOCIATION') THEN
                INSERT INTO organizations.organization(id, name, type, status, contact_email)
                VALUES (gen_random_uuid(), 'Demo udruženje ' || other, 'ASSOCIATION', 'ACTIVE',
                        lower(translate(other, 'šđčćž', 'sdccz')) || '@ribolov.local')
                RETURNING id INTO other_id;
                IF federation IS NOT NULL THEN
                    INSERT INTO organizations.organization_affiliation(id, child_id, parent_id, valid_from)
                    VALUES (gen_random_uuid(), other_id, federation, now());
                END IF;
            END IF;
        END LOOP;
    END;

    -- A system administrator belongs to no organization.
    PERFORM pg_temp.user_assignment('system_admin', current_setting('demo.system_admin_subject'), 'Sis Admin', 'SYSTEM_ADMIN', NULL);
    PERFORM pg_temp.user_assignment('admin', current_setting('demo.admin_subject'), 'Demo administrator', 'ASSOCIATION_ADMIN', organization);
    PERFORM pg_temp.user_assignment('operator', current_setting('demo.operator_subject'), 'Demo operater', 'OPERATOR', organization);
    warden := pg_temp.user_assignment('warden', current_setting('demo.warden_subject'), 'Demo ribočuvar', 'WARDEN', organization);

    PERFORM pg_temp.area('vrbas', 'Demo: rijeka Vrbas', organization);
    PERFORM pg_temp.area('ukrina', 'Demo: rijeka Ukrina', organization);
    PERFORM pg_temp.area('bocac', 'Demo: jezero Bočac', organization);
    -- Illustrative points only. Never publish a guide for a non-demo area or overwrite a guide edited by staff.
    INSERT INTO waters.area_guide(id, jurisdiction_id, title, kind, latitude, longitude, directions, rules, published)
    SELECT gen_random_uuid(), j.id, sample.title, sample.kind, sample.lat, sample.lon,
           'Demo lokacija. Tačka na karti služi samo za provjeru prikaza.',
           'Primjer pravila za testiranje portala. Za stvarne uslove ribolova obratite se nadležnom udruženju.', true
    FROM (VALUES ('vrbas','Demo · Vrbas','RIVER',44.73,17.17),
                 ('ukrina','Demo · Ukrina','RIVER',44.96,17.90),
                 ('bocac','Demo · Bočac','LAKE',44.50,17.14)) sample(ref, title, kind, lat, lon)
    JOIN waters.area_jurisdiction j ON j.area_id = pg_temp.ref(sample.ref)
    WHERE j.organization_id = organization AND j.valid_from <= now() AND (j.valid_until IS NULL OR j.valid_until > now())
      AND j.basis = 'Demo: izmišljen ugovor o upravljanju vodama'
    ON CONFLICT (jurisdiction_id) DO NOTHING;

    -- The warden works on the Vrbas and the lake, not on the Ukrina.
    FOREACH area IN ARRAY ARRAY['vrbas', 'bocac'] LOOP
        IF NOT EXISTS (SELECT 1 FROM access.territorial_authorization t WHERE t.assignment_id = warden
                       AND t.area_id = pg_temp.ref(area) AND t.revoked_at IS NULL) THEN
            INSERT INTO access.territorial_authorization(id, assignment_id, area_id, valid_from)
            VALUES (gen_random_uuid(), warden, pg_temp.ref(area), now());
        END IF;
    END LOOP;

    PERFORM pg_temp.product('day', 'Dnevna dozvola – Vrbas', 'DAY', NULL, 15.00, NULL, ARRAY['vrbas']);
    PERFORM pg_temp.product('week', 'Sedmična dozvola', 'DATE_RANGE', 7, 40.00, NULL, ARRAY['vrbas', 'ukrina']);
    PERFORM pg_temp.product('year', 'Godišnja dozvola', 'CALENDAR_YEAR', NULL, 120.00, NULL, ARRAY['vrbas', 'ukrina', 'bocac']);
    PERFORM pg_temp.product('ukrina_day', 'Dnevna dozvola – Ukrina', 'DAY', NULL, 10.00, NULL, ARRAY['ukrina']);
    PERFORM pg_temp.product('child', 'Dječja dozvola', 'DAY', NULL, 0.00, 'Djeca do 14 godina ribolove besplatno (demo)', ARRAY['vrbas']);

    PERFORM pg_temp.person('ana', 'Ana', 'Marić', DATE '1988-04-12', true);
    PERFORM pg_temp.person('marko', 'Marko', 'Petrović', DATE '1979-09-03', true);
    PERFORM pg_temp.person('jelena', 'Jelena', 'Kovačević', DATE '1992-01-27', true);
    PERFORM pg_temp.person('nikola', 'Nikola', 'Jovanović', DATE '1985-06-30', true);
    PERFORM pg_temp.person('dragan', 'Dragan', 'Savić', DATE '1970-11-08', true);
    PERFORM pg_temp.person('milica', 'Milica', 'Đurić', DATE '1995-03-15', true);
    PERFORM pg_temp.person('stefan', 'Stefan', 'Popović', DATE '1983-07-21', true);
    PERFORM pg_temp.person('luka', 'Luka', 'Marić', DATE '2015-05-02', true);
    PERFORM pg_temp.person('petar', 'Petar', 'Ilić', DATE '1990-02-10', true);
    PERFORM pg_temp.person('sara', 'Sara', 'Tomić', DATE '2001-08-19', false);
    -- The demo administrator is also a person of the association, so that their own profile shows a member.
    PERFORM pg_temp.person('administrator', 'Demo', 'Administrator', DATE '1980-05-14', true);
    -- The demo angler is Jelena, whose yearly permit covers the lake under a ban.
    PERFORM pg_temp.angler('jelena', current_setting('demo.angler_subject'), 'Demo ribolovac');
    -- Linked as an accepted invitation links it, which also gives the administrator's account the angler role.
    PERFORM pg_temp.angler('administrator', current_setting('demo.admin_subject'), 'Demo administrator');
END $$;

-- Members of the current calendar year: two have paid the yearly fee and two have not. Run again in a new year, it
-- makes them members of that year as well. The JMBGs are invented, but match the birth dates and their check digit.
DO $$
BEGIN
    PERFORM pg_temp.category('regular', 'Redovni član', 50.00, date_trunc('year', pg_temp.today())::date);
    PERFORM pg_temp.member('ana', 'regular', '1204988105005', 'DEMO0001', true);
    PERFORM pg_temp.member('marko', 'regular', '0309979100036', 'DEMO0002', false);
    PERFORM pg_temp.member('milica', 'regular', '1503995105026', 'DEMO0003', true);
    PERFORM pg_temp.member('nikola', 'regular', '3006985100046', 'DEMO0004', false);
    PERFORM pg_temp.member('administrator', 'regular', '1405980100077', 'DEMO0005', true);
END $$;

-- The permits of today. Each case stands alone: one that cannot be issued is reported and the others go on.
DO $$
DECLARE today date := pg_temp.today(); permit uuid; scenario text;
BEGIN
    FOREACH scenario IN ARRAY ARRAY['ana', 'marko', 'jelena', 'nikola', 'dragan', 'milica', 'stefan', 'luka'] LOOP
        BEGIN
            CASE scenario
            WHEN 'ana' THEN PERFORM pg_temp.issue(pg_temp.ref('ana'), pg_temp.ref('day'), today, today, 'CASH');
            WHEN 'marko' THEN PERFORM pg_temp.issue(pg_temp.ref('marko'), pg_temp.ref('week'), today, today + 6, 'BANK_TRANSFER');
            WHEN 'jelena' THEN PERFORM pg_temp.issue(pg_temp.ref('jelena'), pg_temp.ref('year'), today, NULL, 'CASH');
            WHEN 'nikola' THEN PERFORM pg_temp.issue(pg_temp.ref('nikola'), pg_temp.ref('day'), today + 1, today + 1, 'CASH');
            WHEN 'dragan' THEN
                -- One revoked permit a day is enough; a revoked one would not stop another from being issued.
                IF EXISTS (SELECT 1 FROM permits.permit p WHERE p.person_id = pg_temp.ref('dragan') AND p.ends_at > now()) THEN
                    RAISE NOTICE 'Preskočeno: Dragan Savić danas već ima dozvolu.';
                    CONTINUE;
                END IF;
                permit := pg_temp.issue(pg_temp.ref('dragan'), pg_temp.ref('day'), today, today, 'CASH');
                IF permit IS NOT NULL THEN
                    PERFORM pg_temp.revoke(permit, 'Ribolov nedozvoljenim sredstvom, prema zapisniku ribočuvara (demo)');
                END IF;
            WHEN 'milica' THEN
                permit := pg_temp.issue(pg_temp.ref('milica'), pg_temp.ref('week'), today, today + 6, 'CASH');
                IF permit IS NOT NULL THEN
                    PERFORM pg_temp.replace(permit,
                        CASE WHEN (SELECT last_name FROM people.person WHERE id = pg_temp.ref('milica')) = 'Đurić'
                             THEN 'Đurić Lukić' ELSE 'Đurić' END,
                        'Zamjena: prezime ispravljeno prema ličnoj karti (demo)');
                END IF;
            WHEN 'stefan' THEN PERFORM pg_temp.issue(pg_temp.ref('stefan'), pg_temp.ref('ukrina_day'), today, today, 'CASH');
            WHEN 'luka' THEN PERFORM pg_temp.issue(pg_temp.ref('luka'), pg_temp.ref('child'), today, today, 'CASH');
            END CASE;
        EXCEPTION WHEN OTHERS THEN
            RAISE WARNING 'Demo slučaj „%” nije izdat: %', scenario, SQLERRM;
        END;
    END LOOP;
    -- A full ban on the lake while the yearly permit, which covers it, is valid: the warden sees the ban.
    IF NOT EXISTS (SELECT 1 FROM rules.fishing_ban b WHERE b.area_id = pg_temp.ref('bocac') AND b.lifted_at IS NULL
                   AND (b.ends_at IS NULL OR b.ends_at > now())) THEN
        INSERT INTO rules.fishing_ban(id, area_id, organization_id, starts_at, ends_at, reason, created_by_id, created_at)
        VALUES (gen_random_uuid(), pg_temp.ref('bocac'), pg_temp.ref('organization'), now(), now() + interval '14 days',
                'Mrijest: privremena potpuna zabrana ribolova (demo)', pg_temp.ref('admin'), now());
    END IF;
END $$;

\echo
\echo 'Dozvole demo udruženja koje danas važe ili tek počinju:'
SELECT p.number AS broj, p.holder_first_name || ' ' || p.holder_last_name AS nosilac, v.name AS dozvola,
       to_char(p.starts_at AT TIME ZONE 'Europe/Sarajevo', 'DD.MM.YYYY. HH24:MI') AS od,
       to_char(p.ends_at AT TIME ZONE 'Europe/Sarajevo', 'DD.MM.YYYY. HH24:MI') AS do,
       CASE WHEN p.revoked_at IS NOT NULL THEN 'opozvana' || CASE WHEN r.id IS NOT NULL THEN ', zamijenjena s ' || r.number ELSE '' END
            WHEN p.starts_at > now() THEN 'počinje kasnije' ELSE 'važi' END AS stanje
FROM permits.permit p
JOIN permits.product_version v ON v.id = p.product_version_id
LEFT JOIN permits.permit r ON r.replaces_id = p.id
WHERE p.organization_id = pg_temp.ref('organization') AND p.ends_at > now()
ORDER BY p.number;

\echo
\echo 'Članovi demo udruženja ove godine:'
SELECT s.last_name || ' ' || s.first_name AS clan, c.name AS kategorija, m.national_id AS jmbg,
       CASE WHEN o.outcome = 'EXEMPTED' THEN 'oslobođen'
            WHEN EXISTS (SELECT 1 FROM billing.payment p WHERE p.obligation_id = o.id AND p.reversed_at IS NULL) THEN 'plaćena'
            ELSE 'nije plaćena' END AS clanarina
FROM membership.membership m
JOIN people.person s ON s.id = m.person_id
JOIN membership.membership_category c ON c.id = m.category_id
LEFT JOIN billing.obligation o ON o.membership_id = m.id
WHERE m.organization_id = pg_temp.ref('organization') AND m.status = 'APPROVED'
  AND m.start_date <= pg_temp.today() AND m.end_date > pg_temp.today()
ORDER BY s.last_name, s.first_name;
COMMIT;
