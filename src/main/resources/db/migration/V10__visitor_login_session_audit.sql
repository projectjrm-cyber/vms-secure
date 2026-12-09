ALTER TABLE visitors ADD COLUMN registration_login_id bigint REFERENCES login_audit(id);
CREATE INDEX visitors_registration_login ON visitors(registration_login_id, check_in_time, id)
    WHERE registration_login_id IS NOT NULL;
CREATE INDEX login_audit_recent ON login_audit(login_time DESC, id DESC);
