ALTER TABLE officer_tenures ADD COLUMN closed_at timestamptz,
    ADD COLUMN officer_name_snapshot varchar(255);
UPDATE officer_tenures t SET officer_name_snapshot = f.name FROM officers f WHERE f.id = t.officer_id;
CREATE INDEX visit_handovers_open_tenure ON visit_handovers (successor_tenure_id, visit_id)
    WHERE closed_at IS NULL;
ALTER TABLE visit_handovers ADD COLUMN decision_at_assignment varchar(255),
    ADD COLUMN status_at_assignment varchar(40);
