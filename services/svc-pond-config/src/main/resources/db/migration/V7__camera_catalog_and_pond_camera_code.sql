-- V7__camera_catalog_and_pond_camera_code.sql
-- Task: OOP-54 [S4-16] | Service: svc-pond-config | Schema: pond_config_schema
-- Refs: SRS FR-FEED-005, FR-POND-001, NFR-SEC-003, contracts/openapi.yaml

CREATE TABLE IF NOT EXISTS pond_config_schema.cameras (
    camera_code      VARCHAR(64)  PRIMARY KEY,
    publish_key_hash VARCHAR(100) NOT NULL,
    status           VARCHAR(16)  NOT NULL DEFAULT 'ACTIVE',
    label            VARCHAR(120) NULL,
    created_by       UUID         NULL,
    created_at       TIMESTAMPTZ  NOT NULL DEFAULT NOW(),
    updated_at       TIMESTAMPTZ  NOT NULL DEFAULT NOW(),
    key_rotated_at   TIMESTAMPTZ  NOT NULL DEFAULT NOW(),
    revoked_at       TIMESTAMPTZ  NULL,
    CONSTRAINT chk_cameras_code_format CHECK (
        camera_code ~ '^[A-Z0-9][A-Z0-9_-]{2,63}$'
    ),
    CONSTRAINT chk_cameras_publish_key_hash_bcrypt CHECK (
        publish_key_hash LIKE '$2%'
    ),
    CONSTRAINT chk_cameras_status CHECK (
        status IN ('ACTIVE', 'REVOKED')
    )
);

CREATE INDEX IF NOT EXISTS idx_cameras_created_at
    ON pond_config_schema.cameras (created_at DESC, camera_code ASC);

ALTER TABLE pond_config_schema.ponds
    ADD COLUMN IF NOT EXISTS camera_code VARCHAR(64) NULL;

ALTER TABLE pond_config_schema.ponds
    ADD CONSTRAINT uq_ponds_camera_code UNIQUE (camera_code);

ALTER TABLE pond_config_schema.ponds
    ADD CONSTRAINT fk_ponds_camera_code FOREIGN KEY (camera_code)
        REFERENCES pond_config_schema.cameras (camera_code);

ALTER TABLE pond_config_schema.ponds
    ADD CONSTRAINT chk_ponds_camera_code_format CHECK (
        camera_code IS NULL OR camera_code ~ '^[A-Z0-9][A-Z0-9_-]{2,63}$'
    );

ALTER TABLE pond_config_schema.ponds
    DROP COLUMN IF EXISTS camera_stream_url;

DO $$
BEGIN
    IF EXISTS (SELECT 1 FROM pg_roles WHERE rolname = 'svc_pond_config') THEN
        GRANT SELECT, INSERT, UPDATE ON TABLE pond_config_schema.cameras
        TO svc_pond_config;
    END IF;
END $$;
