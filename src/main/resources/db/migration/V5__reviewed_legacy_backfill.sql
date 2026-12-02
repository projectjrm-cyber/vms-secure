-- Administrative input only. Populating this manifest is a separate, reviewed step.
CREATE TABLE legacy_visit_backfill (
    visit_id bigint PRIMARY KEY REFERENCES visitors(id),
    commissioner_office_id bigint NOT NULL REFERENCES offices(id),
    tenure_id bigint REFERENCES officer_tenures(id),
    police_station_id bigint REFERENCES police_stations(id),
    verified_identity_key varchar(100),
    applied_at timestamptz,
    CHECK (verified_identity_key IS NULL OR btrim(verified_identity_key) <> '')
);

CREATE TABLE legacy_visitor_identity_links (
    identity_key varchar(100) PRIMARY KEY,
    profile_id bigint NOT NULL UNIQUE REFERENCES visitor_profiles(id)
);

ALTER TABLE visitors ADD COLUMN legacy_normalized_mobile varchar(16);
CREATE INDEX visitors_legacy_normalized_mobile ON visitors (legacy_normalized_mobile)
    WHERE legacy_normalized_mobile IS NOT NULL;

CREATE FUNCTION vms_normalize_legacy_mobile(raw text) RETURNS text
LANGUAGE sql IMMUTABLE PARALLEL SAFE AS $$
    SELECT CASE
        WHEN digits ~ '^[0-9]{10}$' THEN '+91' || digits
        WHEN digits ~ '^91[0-9]{10}$' THEN '+' || digits
        ELSE NULL
    END
    FROM (SELECT regexp_replace(raw, '[^0-9]', '', 'g') AS digits) input
$$;

CREATE FUNCTION vms_preview_commissioner_backfill(target_office bigint)
RETURNS TABLE (ready bigint, already_applied bigint, without_tenure bigint, without_identity bigint,
               missing_manifest bigint, invalid_mapping bigint)
LANGUAGE sql STABLE AS $$
    WITH pending AS (
        SELECT m.*, v.office_id, v.full_name, v.mobile_number, v.visit_date, v.check_in_time
        FROM legacy_visit_backfill m JOIN visitors v ON v.id = m.visit_id
        WHERE m.commissioner_office_id = target_office AND m.applied_at IS NULL
    ), invalid AS (
        SELECT p.visit_id
        FROM pending p
        LEFT JOIN offices o ON o.id = p.commissioner_office_id AND o.office_type = 'COMMISSIONER'
        LEFT JOIN officer_tenures t ON t.id = p.tenure_id AND t.office_id = p.commissioner_office_id
        LEFT JOIN legacy_visitor_identity_links link ON link.identity_key = p.verified_identity_key
        LEFT JOIN visitor_profiles profile ON profile.id = link.profile_id
        WHERE o.id IS NULL OR p.office_id IS NOT NULL
            OR (p.tenure_id IS NOT NULL AND (
                t.id IS NULL OR coalesce(CAST(p.check_in_time AS date), p.visit_date) IS NULL
                OR coalesce(CAST(p.check_in_time AS date), p.visit_date) < t.starts_on
                OR coalesce(CAST(p.check_in_time AS date), p.visit_date) > t.ends_on))
            OR (p.police_station_id IS NOT NULL AND NOT EXISTS (
                SELECT 1 FROM office_police_stations m
                WHERE m.office_id = p.commissioner_office_id AND m.police_station_id = p.police_station_id))
            OR (p.verified_identity_key IS NOT NULL AND (
                nullif(btrim(p.full_name), '') IS NULL OR vms_normalize_legacy_mobile(p.mobile_number) IS NULL
                OR (profile.id IS NOT NULL AND (
                    lower(btrim(profile.full_name)) <> lower(btrim(p.full_name))
                    OR profile.normalized_mobile <> vms_normalize_legacy_mobile(p.mobile_number)))))
        UNION
        SELECT p.visit_id FROM pending p JOIN (
            SELECT verified_identity_key FROM pending WHERE verified_identity_key IS NOT NULL
            GROUP BY verified_identity_key
            HAVING count(DISTINCT (lower(btrim(full_name)), vms_normalize_legacy_mobile(mobile_number))) > 1
        ) conflicts USING (verified_identity_key)
    )
    SELECT
        (SELECT count(*) FROM pending),
        (SELECT count(*) FROM legacy_visit_backfill WHERE commissioner_office_id = target_office AND applied_at IS NOT NULL),
        (SELECT count(*) FROM pending WHERE tenure_id IS NULL),
        (SELECT count(*) FROM pending WHERE verified_identity_key IS NULL),
        (SELECT count(*) FROM visitors v WHERE v.office_id IS NULL AND NOT EXISTS (
            SELECT 1 FROM legacy_visit_backfill m WHERE m.visit_id = v.id AND m.commissioner_office_id = target_office)),
        (SELECT count(*) FROM invalid)
$$;

CREATE FUNCTION vms_apply_commissioner_backfill(target_office bigint, actor_id bigint, approval_reference text)
RETURNS bigint
LANGUAGE plpgsql AS $$
DECLARE
    preview record;
    identity_row record;
    new_profile bigint;
    changed bigint;
BEGIN
    IF approval_reference IS NULL OR btrim(approval_reference) = '' OR length(approval_reference) > 255 THEN
        RAISE EXCEPTION 'A reviewed departmental authorization reference is required';
    END IF;
    IF NOT EXISTS (SELECT 1 FROM users WHERE id = actor_id AND active AND role = 'SUPER_ADMIN') THEN
        RAISE EXCEPTION 'The migration must be attributed to an active Super Admin';
    END IF;

    -- The operator must pause writes during cutover. These locks also prevent a concurrent
    -- backfill or legacy registration from changing the reconciliation set mid-transaction.
    LOCK TABLE offices, officer_tenures, office_police_stations, users IN SHARE MODE;
    PERFORM 1 FROM offices WHERE id = target_office AND active AND office_type = 'COMMISSIONER';
    IF NOT FOUND THEN
        RAISE EXCEPTION 'Select the reviewed Commissioner office';
    END IF;
    LOCK TABLE visitors, legacy_visit_backfill, visitor_profiles, legacy_visitor_identity_links
        IN SHARE ROW EXCLUSIVE MODE;
    SELECT * INTO preview FROM vms_preview_commissioner_backfill(target_office);
    IF preview.missing_manifest > 0 OR preview.invalid_mapping > 0 THEN
        RAISE EXCEPTION 'Reconcile the manifest before applying it (missing %, invalid %)',
            preview.missing_manifest, preview.invalid_mapping;
    END IF;
    IF preview.ready = 0 THEN
        RETURN 0;
    END IF;

    FOR identity_row IN
        SELECT DISTINCT ON (m.verified_identity_key)
            m.verified_identity_key, btrim(v.full_name) AS full_name, vms_normalize_legacy_mobile(v.mobile_number) AS mobile
        FROM legacy_visit_backfill m JOIN visitors v ON v.id = m.visit_id
        WHERE m.commissioner_office_id = target_office AND m.applied_at IS NULL AND m.verified_identity_key IS NOT NULL
          AND NOT EXISTS (SELECT 1 FROM legacy_visitor_identity_links l WHERE l.identity_key = m.verified_identity_key)
        ORDER BY m.verified_identity_key, m.visit_id
    LOOP
        INSERT INTO visitor_profiles(full_name, normalized_mobile)
        VALUES (identity_row.full_name, identity_row.mobile) RETURNING id INTO new_profile;
        INSERT INTO legacy_visitor_identity_links(identity_key, profile_id)
        VALUES (identity_row.verified_identity_key, new_profile);
    END LOOP;

    UPDATE visitors v SET
        office_id = target_office,
        officer_tenure_id = m.tenure_id,
        officer_id = t.officer_id,
        police_station_id = m.police_station_id,
        visitor_profile_id = link.profile_id,
        officer_name_snapshot = coalesce(nullif(v.contact_person, ''), t.officer_name_snapshot),
        officer_designation_snapshot = d.name,
        office_name_snapshot = o.name,
        legacy_normalized_mobile = vms_normalize_legacy_mobile(v.mobile_number)
    FROM legacy_visit_backfill m
    JOIN offices o ON o.id = m.commissioner_office_id
    LEFT JOIN officer_tenures t ON t.id = m.tenure_id
    LEFT JOIN officer_designations d ON d.id = t.designation_id
    LEFT JOIN legacy_visitor_identity_links link ON link.identity_key = m.verified_identity_key
    WHERE v.id = m.visit_id AND m.commissioner_office_id = target_office AND m.applied_at IS NULL AND v.office_id IS NULL;
    GET DIAGNOSTICS changed = ROW_COUNT;

    UPDATE legacy_visit_backfill SET applied_at = now()
    WHERE commissioner_office_id = target_office AND applied_at IS NULL;
    INSERT INTO audit_events(actor_user_id, actor_type, action, office_id, record_type, record_id, authorization_reference, scope_summary)
    VALUES(actor_id, 'MIGRATION', 'LEGACY_VISITS_BACKFILLED', target_office, 'OFFICE', target_office, btrim(approval_reference),
        'Visits=' || changed || ', unknown tenure=' || preview.without_tenure || ', unlinked identity=' || preview.without_identity);
    RETURN changed;
END
$$;
