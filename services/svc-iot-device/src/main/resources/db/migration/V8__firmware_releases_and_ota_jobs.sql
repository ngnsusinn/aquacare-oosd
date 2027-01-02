-- V8__firmware_releases_and_ota_jobs.sql
-- Task: OOP-57 [S4-02] | Service: svc-iot-device | Schema: iot_device_schema
-- Refs: SRS FR-DEV-003, NFR-SEC-003, NFR-SEC-004, SRS B.2 ERD,
--       contracts/openapi.yaml v0.2.6, contracts/asyncapi.yaml v0.2.4

ALTER TABLE iot_device_schema.device_runtime_states
    ADD COLUMN IF NOT EXISTS stm32_fw_version VARCHAR(64) NULL;

ALTER TABLE iot_device_schema.device_runtime_states
    DROP CONSTRAINT IF EXISTS chk_device_runtime_states_stm32_fw_not_blank,
    ADD CONSTRAINT chk_device_runtime_states_stm32_fw_not_blank CHECK (
        stm32_fw_version IS NULL OR length(trim(stm32_fw_version)) > 0
    );

-- Kho gói firmware đã ký (ESP32 và STM32_BUNDLE được phép dùng cùng số phiên bản).
CREATE TABLE IF NOT EXISTS iot_device_schema.firmware_releases (
    id              UUID         PRIMARY KEY,
    version_tag     VARCHAR(32)  NOT NULL,
    target_mcu      VARCHAR(16)  NOT NULL,
    release_notes   TEXT         NOT NULL,
    binary_url      VARCHAR(512) NOT NULL,
    sha256_checksum CHAR(64)     NOT NULL,
    size_bytes      BIGINT       NOT NULL,
    signature_algo  VARCHAR(32)  NOT NULL,
    is_published    BOOLEAN      NOT NULL DEFAULT TRUE,
    published_by    UUID         NOT NULL,
    created_at      TIMESTAMPTZ  NOT NULL DEFAULT NOW(),
    CONSTRAINT uq_firmware_releases_version_target UNIQUE (version_tag, target_mcu),
    CONSTRAINT chk_firmware_releases_version_tag CHECK (
        version_tag ~ '^v?(0|[1-9][0-9]*)\.(0|[1-9][0-9]*)\.(0|[1-9][0-9]*)$'
    ),
    CONSTRAINT chk_firmware_releases_target_mcu CHECK (
        target_mcu IN ('ESP32', 'STM32_BUNDLE')
    ),
    CONSTRAINT chk_firmware_releases_notes_not_blank CHECK (
        length(trim(release_notes)) > 0
    ),
    CONSTRAINT chk_firmware_releases_binary_url_not_blank CHECK (
        length(trim(binary_url)) > 0
    ),
    CONSTRAINT chk_firmware_releases_sha256 CHECK (
        sha256_checksum ~ '^[0-9a-f]{64}$'
    ),
    CONSTRAINT chk_firmware_releases_size_bytes CHECK (
        size_bytes > 512
    ),
    CONSTRAINT chk_firmware_releases_sig_algo_not_blank CHECK (
        length(trim(signature_algo)) > 0
    )
);

CREATE INDEX IF NOT EXISTS idx_firmware_releases_target_created
    ON iot_device_schema.firmware_releases (target_mcu, created_at DESC)
    WHERE is_published = TRUE;

CREATE INDEX IF NOT EXISTS idx_firmware_releases_created
    ON iot_device_schema.firmware_releases (created_at DESC)
    WHERE is_published = TRUE;

-- Theo dõi tiến trình cập nhật OTA; tách rõ bước VERIFYING và REBOOTING theo SRS FR-DEV-003.
CREATE TABLE IF NOT EXISTS iot_device_schema.ota_jobs (
    id                  UUID         PRIMARY KEY,
    device_mac          VARCHAR(17)  NOT NULL,
    logical_pond_id     UUID         NOT NULL,
    release_id          UUID         NOT NULL,
    command_id          VARCHAR(64)  NOT NULL,
    target_mcu          VARCHAR(16)  NOT NULL,
    version_tag         VARCHAR(32)  NOT NULL,
    job_status          VARCHAR(24)  NOT NULL,
    progress_percent    SMALLINT     NOT NULL DEFAULT 0,
    error_code          VARCHAR(64)  NULL,
    detail              VARCHAR(255) NULL,
    actor_user_id       UUID         NOT NULL,
    correlation_id      VARCHAR(128) NOT NULL,
    download_expires_at TIMESTAMPTZ  NOT NULL,
    expires_at          TIMESTAMPTZ  NOT NULL,
    created_at          TIMESTAMPTZ  NOT NULL DEFAULT NOW(),
    updated_at          TIMESTAMPTZ  NOT NULL DEFAULT NOW(),
    completed_at        TIMESTAMPTZ  NULL,
    CONSTRAINT fk_ota_jobs_device_mac FOREIGN KEY (device_mac)
        REFERENCES iot_device_schema.device_runtime_states (device_mac),
    CONSTRAINT fk_ota_jobs_release_id FOREIGN KEY (release_id)
        REFERENCES iot_device_schema.firmware_releases (id),
    CONSTRAINT uq_ota_jobs_command_id UNIQUE (command_id),
    CONSTRAINT chk_ota_jobs_mac_format CHECK (
        device_mac ~ '^[0-9A-F]{12}$'
    ),
    CONSTRAINT chk_ota_jobs_target_mcu CHECK (
        target_mcu IN ('ESP32', 'STM32_BUNDLE')
    ),
    CONSTRAINT chk_ota_jobs_status CHECK (
        job_status IN (
            'PENDING',
            'DOWNLOADING',
            'VERIFYING',
            'FLASHING',
            'REBOOTING',
            'SUCCEEDED',
            'ROLLED_BACK',
            'FAILED'
        )
    ),
    CONSTRAINT chk_ota_jobs_progress_percent CHECK (
        progress_percent BETWEEN 0 AND 100
    ),
    CONSTRAINT chk_ota_jobs_version_tag CHECK (
        version_tag ~ '^v?(0|[1-9][0-9]*)\.(0|[1-9][0-9]*)\.(0|[1-9][0-9]*)$'
    ),
    CONSTRAINT chk_ota_jobs_correlation_not_blank CHECK (
        length(trim(correlation_id)) > 0
    )
);

-- Chống kích hoạt 2 lệnh OTA đồng thời trên cùng một bo mạch ở tầng CSDL.
CREATE UNIQUE INDEX IF NOT EXISTS uq_ota_jobs_device_mac_active
    ON iot_device_schema.ota_jobs (device_mac)
    WHERE job_status IN ('PENDING', 'DOWNLOADING', 'VERIFYING', 'FLASHING', 'REBOOTING');

CREATE INDEX IF NOT EXISTS idx_ota_jobs_active_expires
    ON iot_device_schema.ota_jobs (expires_at ASC)
    WHERE job_status IN ('PENDING', 'DOWNLOADING', 'VERIFYING', 'FLASHING', 'REBOOTING');

CREATE INDEX IF NOT EXISTS idx_ota_jobs_mac_created
    ON iot_device_schema.ota_jobs (device_mac, created_at DESC);

DO $$
BEGIN
    IF EXISTS (SELECT 1 FROM pg_roles WHERE rolname = 'svc_iot_device') THEN
        GRANT SELECT, INSERT, UPDATE, DELETE ON TABLE
            iot_device_schema.firmware_releases,
            iot_device_schema.ota_jobs
        TO svc_iot_device;
    END IF;
END $$;
