-- V6__relay_schedule_idempotency.sql
-- Task: OOP-87 [S4-10] | Service: svc-pond-config | Schema: pond_config_schema
-- Refs: SRS FR-DEV-001, V-44, contracts/openapi.yaml

CREATE TABLE IF NOT EXISTS pond_config_schema.relay_schedule_put_results (
    actor_id     UUID        NOT NULL,
    pond_id      UUID        NOT NULL REFERENCES pond_config_schema.ponds(id) ON DELETE CASCADE,
    relay_code   VARCHAR(16) NOT NULL,
    request_key  UUID        NOT NULL,
    request_body JSONB       NOT NULL,
    created_at   TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    PRIMARY KEY (actor_id, pond_id, relay_code, request_key),
    CONSTRAINT chk_relay_schedule_put_relay CHECK (relay_code IN ('PUMP', 'AERATOR'))
);

DO $$
BEGIN
    IF EXISTS (SELECT 1 FROM pg_roles WHERE rolname = 'svc_pond_config') THEN
        GRANT SELECT, INSERT ON TABLE pond_config_schema.relay_schedule_put_results
        TO svc_pond_config;
    END IF;
END $$;
