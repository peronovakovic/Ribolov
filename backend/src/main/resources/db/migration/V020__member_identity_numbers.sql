-- The association records the member's personal identification number (JMBG) and identity card number with the
-- membership, not with the person: a person is anyone known to the system, a member is the association's own record.
-- Both are optional, because a member from abroad may have neither. They are written with the request and never
-- changed afterwards; the existing column grant (status, version) already keeps them out of updates.
ALTER TABLE membership.membership
    ADD COLUMN national_id varchar(13),
    ADD COLUMN identity_card_number varchar(30),
    ADD CONSTRAINT ck_membership_national_id CHECK (national_id IS NULL OR national_id ~ '^[0-9]{13}$'),
    ADD CONSTRAINT ck_membership_identity_card CHECK (identity_card_number IS NULL
        OR (length(identity_card_number) BETWEEN 1 AND 30 AND identity_card_number = btrim(identity_card_number)));
