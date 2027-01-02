-- V9__create_device_mqtt_credentials.sql
-- Task: OOP-52 [S4-14] | Service: svc-iot-device | Schema: iot_device_schema
-- Refs: SRS FR-DEV-001, NFR-SEC-004, Mosquitto Dynamic Security (per-MAC credentials)

CREATE TABLE IF NOT EXISTS iot_device_schema.device_mqtt_credentials (
    device_mac         VARCHAR(17) PRIMARY KEY,
    mqtt_username      VARCHAR(32) NOT NULL,
    role_name          VARCHAR(64) NOT NULL,
    status             VARCHAR(16) NOT NULL,
    rotation_count     INTEGER     NOT NULL DEFAULT 0,
    issued_at          TIMESTAMPTZ NOT NULL,
    issued_by          UUID        NOT NULL,
    reissued_at        TIMESTAMPTZ NULL,
    reissued_by        UUID        NULL,
    first_connected_at TIMESTAMPTZ NULL,
    revoked_at         TIMESTAMPTZ NULL,
    revoked_by         UUID        NULL,
    created_at         TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    updated_at         TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    CONSTRAINT chk_device_mqtt_credentials_mac CHECK (device_mac ~ '^[0-9A-F]{12}$'),
    CONSTRAINT chk_device_mqtt_credentials_username CHECK (mqtt_username = device_mac),
    CONSTRAINT chk_device_mqtt_credentials_role CHECK (role_name = 'device-' || device_mac),
    CONSTRAINT chk_device_mqtt_credentials_status CHECK (status IN ('ACTIVE', 'REVOKED')),
    CONSTRAINT chk_device_mqtt_credentials_rotation CHECK (rotation_count >= 0),
    CONSTRAINT chk_device_mqtt_credentials_revocation_consistency CHECK (
        (status = 'ACTIVE' AND revoked_at IS NULL AND revoked_by IS NULL)
        OR (status = 'REVOKED' AND revoked_at IS NOT NULL AND revoked_by IS NOT NULL)
    )
);

CREATE INDEX IF NOT EXISTS idx_device_mqtt_credentials_status
    ON iot_device_schema.device_mqtt_credentials (status, updated_at DESC);

DO $$
BEGIN
    IF EXISTS (SELECT 1 FROM pg_roles WHERE rolname = 'svc_iot_device') THEN
        GRANT SELECT, INSERT, UPDATE, DELETE ON TABLE iot_device_schema.device_mqtt_credentials TO svc_iot_device;
    END IF;
END $$;
