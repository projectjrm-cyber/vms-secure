ALTER TABLE visitors ADD COLUMN photo_key varchar(255), ADD COLUMN id_proof_key varchar(255);
ALTER TABLE visitor_registration_keys ADD COLUMN expires_at timestamptz;
CREATE INDEX visitor_registration_expiring ON visitor_registration_keys(expires_at) WHERE expires_at IS NOT NULL;
