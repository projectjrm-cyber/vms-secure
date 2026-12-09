ALTER TABLE visitors ADD COLUMN notification_recipient varchar(20);

ALTER TABLE organizational_permissions
    ADD COLUMN required_role varchar(40),
    ADD COLUMN required_designation_id bigint REFERENCES officer_designations(id);

CREATE OR REPLACE FUNCTION authorized_reporting_offices(actor bigint, action varchar)
RETURNS TABLE(office_id bigint) LANGUAGE sql STABLE AS $$
    WITH RECURSIVE memberships AS (
        SELECT DISTINCT m.office_id, t.designation_id
        FROM office_memberships m JOIN users u ON u.id = m.user_id AND u.active
        JOIN offices o ON o.id = m.office_id AND o.active
        LEFT JOIN organizational_units unit ON unit.id = o.unit_id
        LEFT JOIN officer_tenures t ON t.id = m.officer_tenure_id AND t.office_id = m.office_id
            AND t.ends_on IS NULL AND t.starts_on <= CAST(now() AT TIME ZONE 'Asia/Kolkata' AS date)
        LEFT JOIN officers f ON f.id = t.officer_id AND f.active
        WHERE m.user_id = actor AND (unit.id IS NULL OR unit.active)
          AND m.starts_on <= CAST(now() AT TIME ZONE 'Asia/Kolkata' AS date)
          AND (m.ends_on IS NULL OR m.ends_on > CAST(now() AT TIME ZONE 'Asia/Kolkata' AS date))
          AND (m.officer_tenure_id IS NULL OR f.id IS NOT NULL)
    ), grants AS (
        SELECT p.office_id, o.unit_id, p.include_descendants FROM organizational_permissions p
        JOIN users u ON u.id = p.user_id AND u.active
        JOIN offices o ON o.id = p.office_id AND o.active
        LEFT JOIN organizational_units unit ON unit.id = o.unit_id
        WHERE p.user_id = actor AND p.operation = action AND (unit.id IS NULL OR unit.active)
          AND (p.required_role IS NULL OR p.required_role = u.role)
          AND EXISTS (SELECT 1 FROM memberships m WHERE
              (NOT p.include_descendants OR m.office_id = p.office_id)
              AND (p.required_designation_id IS NULL OR m.designation_id = p.required_designation_id))
    ), tree(id) AS (
        SELECT unit_id FROM grants WHERE include_descendants AND unit_id IS NOT NULL
        UNION
        SELECT u.id FROM organizational_units u JOIN tree t ON t.id = u.parent_id WHERE u.active
    )
    SELECT m.office_id FROM memberships m WHERE action = 'REPORT'
    UNION SELECT g.office_id FROM grants g
    UNION SELECT o.id FROM offices o JOIN tree t ON t.id = o.unit_id WHERE o.active
$$;

ALTER TABLE officer_tenures ADD CONSTRAINT officer_tenures_id_office_key UNIQUE(id, office_id);
ALTER TABLE office_memberships ADD CONSTRAINT office_membership_tenure_office
    FOREIGN KEY (officer_tenure_id, office_id) REFERENCES officer_tenures(id, office_id);
CREATE INDEX office_memberships_tenure ON office_memberships(officer_tenure_id)
    WHERE officer_tenure_id IS NOT NULL;
