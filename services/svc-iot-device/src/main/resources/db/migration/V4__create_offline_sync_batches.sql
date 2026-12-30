-- V4__create_offline_sync_batches.sql
-- Task: OOP-42 [S3-06] | Service: svc-iot-device | Schema: iot_device_schema
-- Refs: SRS FR-DEV-002, NFR-REL-002, NFR-REL-004, contracts/asyncapi.yaml v0.2.2

CREATE TABLE IF NOT EXISTS iot_device_schema.offline_sync_batches (
    device_mac      VARCHAR(17)  NOT NULL,
    batch_id        VARCHAR(128) NOT NULL,
    logical_pond_id UUID         NOT NULL,
    record_count    INTEGER      NOT NULL,
    inserted_rows   INTEGER      NOT NULL,
    overflowed      BOOLEAN      NOT NULL DEFAULT FALSE,
    confirmed_at    TIMESTAMPTZ  NOT NULL DEFAULT NOW(),
    PRIMARY KEY (device_mac, batch_id),
    CONSTRAINT chk_offline_sync_batches_mac_format CHECK (
        device_mac ~ '^[0-9A-F]{12}$'
    ),
    CONSTRAINT chk_offline_sync_batches_batch_id_not_blank CHECK (
        length(trim(batch_id)) > 0
    ),
    CONSTRAINT chk_offline_sync_batches_counts_non_negative CHECK (
        record_count >= 0 AND inserted_rows >= 0
    )
);

CREATE INDEX IF NOT EXISTS idx_telemetry_logs_mac_channel_recorded_at
    ON iot_device_schema.telemetry_logs (device_mac, channel_code, recorded_at);

DO $$
BEGIN
    IF EXISTS (SELECT 1 FROM pg_roles WHERE rolname = 'svc_iot_device') THEN
        GRANT SELECT, INSERT, UPDATE, DELETE ON TABLE
            iot_device_schema.offline_sync_batches
        TO svc_iot_device;
    END IF;
END $$;
