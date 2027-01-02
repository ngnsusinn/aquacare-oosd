-- V8__relay_schedules_and_sync.sql
-- Task: OOP-87 [S4-10] | Service: svc-iot-device | Schema: iot_device_schema
-- Refs: SRS FR-DEV-001, V-44, contracts/asyncapi.yaml

ALTER TABLE iot_device_schema.device_commands
    ALTER COLUMN command_type TYPE VARCHAR(32);

ALTER TABLE iot_device_schema.device_commands
    DROP CONSTRAINT IF EXISTS chk_device_commands_type,
    ADD CONSTRAINT chk_device_commands_type CHECK (
        command_type IN ('RELAY', 'SET_MASK', 'SET_RELAY_SCHEDULE')
    ),
    DROP CONSTRAINT IF EXISTS chk_device_commands_payload_shape,
    ADD CONSTRAINT chk_device_commands_payload_shape CHECK (
        (command_type = 'RELAY' AND relay_code IS NOT NULL AND desired_on IS NOT NULL AND desired_mask IS NULL)
        OR (command_type = 'SET_MASK' AND desired_mask IS NOT NULL AND relay_code IS NULL AND desired_on IS NULL)
        OR (command_type = 'SET_RELAY_SCHEDULE' AND relay_code IS NOT NULL AND desired_on IS NULL AND desired_mask IS NULL)
    );

CREATE TABLE IF NOT EXISTS iot_device_schema.device_relay_schedules (
    device_mac          VARCHAR(17) NOT NULL,
    relay_code          VARCHAR(16) NOT NULL,
    logical_pond_id     UUID        NULL,
    schedules_json      JSONB       NOT NULL DEFAULT '[]'::jsonb,
    sync_status         VARCHAR(16) NOT NULL DEFAULT 'SYNCED',
    sync_command_id     VARCHAR(64) NULL,
    schedule_updated_at TIMESTAMPTZ NULL,
    updated_at          TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    PRIMARY KEY (device_mac, relay_code),
    CONSTRAINT chk_device_relay_schedules_mac CHECK (device_mac ~ '^[0-9A-F]{12}$'),
    CONSTRAINT chk_device_relay_schedules_relay CHECK (relay_code IN ('PUMP', 'AERATOR')),
    CONSTRAINT chk_device_relay_schedules_sync CHECK (sync_status IN ('SYNCED', 'PENDING_SYNC')),
    CONSTRAINT chk_device_relay_schedules_array CHECK (jsonb_typeof(schedules_json) = 'array')
);

CREATE INDEX IF NOT EXISTS idx_device_relay_schedules_pending
    ON iot_device_schema.device_relay_schedules (device_mac)
    WHERE sync_status = 'PENDING_SYNC';

CREATE TABLE IF NOT EXISTS iot_device_schema.pending_schedule_events (
    event_id        UUID         PRIMARY KEY,
    logical_pond_id UUID         NOT NULL,
    device_mac      VARCHAR(17)  NOT NULL,
    relay_code      VARCHAR(16)  NOT NULL,
    schedules_json  JSONB        NOT NULL,
    correlation_id  VARCHAR(128) NOT NULL,
    occurred_at     TIMESTAMPTZ  NOT NULL,
    received_at     TIMESTAMPTZ  NOT NULL DEFAULT NOW(),
    CONSTRAINT chk_pending_schedule_events_mac CHECK (device_mac ~ '^[0-9A-F]{12}$'),
    CONSTRAINT chk_pending_schedule_events_relay CHECK (relay_code IN ('PUMP', 'AERATOR')),
    CONSTRAINT chk_pending_schedule_events_array CHECK (jsonb_typeof(schedules_json) = 'array')
);

CREATE INDEX IF NOT EXISTS idx_pending_schedule_events_mac_pond_occurred
    ON iot_device_schema.pending_schedule_events (device_mac, logical_pond_id, occurred_at ASC);

DO $$
BEGIN
    IF EXISTS (SELECT 1 FROM pg_roles WHERE rolname = 'svc_iot_device') THEN
        GRANT SELECT, INSERT, UPDATE, DELETE ON TABLE
            iot_device_schema.device_relay_schedules,
            iot_device_schema.pending_schedule_events
        TO svc_iot_device;
    END IF;
END $$;
