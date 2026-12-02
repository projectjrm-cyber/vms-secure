ALTER TABLE audit_events ADD COLUMN scope_summary varchar(500);
CREATE INDEX audit_events_time ON audit_events (occurred_at DESC, id DESC);
CREATE INDEX visitors_historical_name ON visitors (lower(full_name) text_pattern_ops);
CREATE INDEX visitors_historical_mobile ON visitors (mobile_number, check_in_time DESC);
CREATE INDEX visitors_historical_time ON visitors (check_in_time DESC, id DESC);
