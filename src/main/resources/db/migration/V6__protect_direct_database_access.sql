-- Application traffic uses its JDBC database owner. Public API roles must use no app tables directly.
DO $$
DECLARE
    table_name text;
    api_role text;
BEGIN
    FOREACH table_name IN ARRAY ARRAY[
        'users', 'officers', 'visitors', 'login_audit', 'offices', 'officer_designations',
        'officer_tenures', 'police_stations', 'office_police_stations', 'visitor_profiles',
        'historical_access_grants', 'visit_handovers', 'audit_events',
        'legacy_visit_backfill', 'legacy_visitor_identity_links'
    ] LOOP
        EXECUTE format('ALTER TABLE %I ENABLE ROW LEVEL SECURITY', table_name);
        EXECUTE format('REVOKE ALL ON TABLE %I FROM PUBLIC', table_name);
        FOREACH api_role IN ARRAY ARRAY['anon', 'authenticated'] LOOP
            IF EXISTS (SELECT 1 FROM pg_roles WHERE rolname = api_role) THEN
                EXECUTE format('REVOKE ALL ON TABLE %I FROM %I', table_name, api_role);
            END IF;
        END LOOP;
    END LOOP;
END $$;

REVOKE EXECUTE ON FUNCTION vms_apply_commissioner_backfill(bigint, bigint, text) FROM PUBLIC;
REVOKE EXECUTE ON FUNCTION vms_preview_commissioner_backfill(bigint) FROM PUBLIC;

DO $$
DECLARE api_role text;
BEGIN
    FOREACH api_role IN ARRAY ARRAY['anon', 'authenticated'] LOOP
        IF EXISTS (SELECT 1 FROM pg_roles WHERE rolname = api_role) THEN
            EXECUTE format('REVOKE EXECUTE ON FUNCTION vms_apply_commissioner_backfill(bigint, bigint, text) FROM %I', api_role);
            EXECUTE format('REVOKE EXECUTE ON FUNCTION vms_preview_commissioner_backfill(bigint) FROM %I', api_role);
        END IF;
    END LOOP;
END $$;
