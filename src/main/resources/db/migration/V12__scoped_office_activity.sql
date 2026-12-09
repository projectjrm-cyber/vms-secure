ALTER TABLE login_audit ADD COLUMN office_id bigint REFERENCES offices(id);
CREATE INDEX login_audit_office_recent ON login_audit(office_id, login_time DESC, id DESC)
    WHERE office_id IS NOT NULL;

ALTER TABLE organizational_permissions DROP CONSTRAINT organizational_permissions_operation_check;
ALTER TABLE organizational_permissions ADD CONSTRAINT organizational_permissions_operation_check
    CHECK (operation IN ('REPORT', 'HISTORY', 'EXPORT_HISTORY', 'OFFICE_ACTIVITY'));
