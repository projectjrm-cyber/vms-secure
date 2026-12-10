CREATE TABLE whatsapp_provider_credentials (
    provider varchar(10) PRIMARY KEY CHECK (provider IN ('TWILIO', 'META')),
    encrypted_config bytea NOT NULL,
    changed_by bigint NOT NULL,
    changed_at timestamptz NOT NULL DEFAULT now()
);

ALTER TABLE whatsapp_provider_credentials ENABLE ROW LEVEL SECURITY;
REVOKE ALL ON whatsapp_provider_credentials FROM PUBLIC;
