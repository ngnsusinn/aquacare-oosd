-- V1__create_notification_tables.sql
-- Task: OOP-84 [S4-07] | Service: svc-notification | Schema: notification_schema
-- Refs: SRS FR-MON-002, NFR-REL-004, SRS B.2 ERD, V-36 (QD-03-02), V-38, V-42

CREATE TABLE IF NOT EXISTS notification_schema.processed_events (
    event_id     UUID         PRIMARY KEY,
    event_type   VARCHAR(100) NOT NULL,
    routing_key  VARCHAR(150) NOT NULL,
    processed_at TIMESTAMPTZ  NOT NULL DEFAULT NOW(),
    CONSTRAINT chk_notif_processed_events_type_not_blank CHECK (length(trim(event_type)) > 0),
    CONSTRAINT chk_notif_processed_events_key_not_blank CHECK (length(trim(routing_key)) > 0)
);

CREATE TABLE IF NOT EXISTS notification_schema.pond_notification_projection (
    pond_id                    UUID         PRIMARY KEY,
    owner_user_id              UUID         NOT NULL,
    pond_name                  VARCHAR(120) NOT NULL,
    notify_channels_by_channel JSONB        NOT NULL DEFAULT '{}'::jsonb,
    is_deleted                 BOOLEAN      NOT NULL DEFAULT FALSE,
    deleted_at                 TIMESTAMPTZ  NULL,
    source_updated_at          TIMESTAMPTZ  NOT NULL,
    updated_at                 TIMESTAMPTZ  NOT NULL DEFAULT NOW(),
    CONSTRAINT chk_pond_notif_proj_name_not_blank CHECK (length(trim(pond_name)) > 0),
    CONSTRAINT chk_pond_notif_proj_channels_object CHECK (
        jsonb_typeof(notify_channels_by_channel) = 'object'
    )
);

CREATE INDEX IF NOT EXISTS idx_pond_notif_proj_owner
    ON notification_schema.pond_notification_projection (owner_user_id);

CREATE TABLE IF NOT EXISTS notification_schema.user_contact_projection (
    user_id           UUID         PRIMARY KEY,
    full_name         VARCHAR(120) NOT NULL,
    email             VARCHAR(254) NOT NULL,
    source_updated_at TIMESTAMPTZ  NOT NULL,
    updated_at        TIMESTAMPTZ  NOT NULL DEFAULT NOW(),
    CONSTRAINT chk_user_contact_proj_name_not_blank CHECK (length(trim(full_name)) > 0),
    CONSTRAINT chk_user_contact_proj_email_not_blank CHECK (length(trim(email)) > 0)
);

CREATE TABLE IF NOT EXISTS notification_schema.telegram_links (
    user_id           UUID        PRIMARY KEY,
    chat_id           BIGINT      NOT NULL,
    telegram_username VARCHAR(64) NULL,
    linked_at         TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    updated_at        TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    CONSTRAINT uq_telegram_links_chat_id UNIQUE (chat_id)
);

CREATE TABLE IF NOT EXISTS notification_schema.telegram_link_tokens (
    token_hash CHAR(64)    PRIMARY KEY,
    user_id    UUID        NOT NULL,
    expires_at TIMESTAMPTZ NOT NULL,
    used_at    TIMESTAMPTZ NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    CONSTRAINT chk_telegram_link_tokens_sha256 CHECK (token_hash ~ '^[0-9a-f]{64}$')
);

CREATE INDEX IF NOT EXISTS idx_telegram_link_tokens_user_expires
    ON notification_schema.telegram_link_tokens (user_id, expires_at DESC);

CREATE TABLE IF NOT EXISTS notification_schema.telegram_bot_state (
    bot_key           VARCHAR(64) PRIMARY KEY,
    last_update_id    BIGINT      NOT NULL DEFAULT 0,
    poll_locked_until TIMESTAMPTZ NULL,
    updated_at        TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

INSERT INTO notification_schema.telegram_bot_state (bot_key, last_update_id)
VALUES ('default', 0)
ON CONFLICT (bot_key) DO NOTHING;

CREATE TABLE IF NOT EXISTS notification_schema.alert_incident_states (
    incident_key     VARCHAR(128) PRIMARY KEY,
    active           BOOLEAN      NOT NULL DEFAULT TRUE,
    last_notified_at TIMESTAMPTZ  NOT NULL,
    last_severity    VARCHAR(16)  NOT NULL,
    updated_at       TIMESTAMPTZ  NOT NULL DEFAULT NOW(),
    CONSTRAINT chk_alert_incident_severity CHECK (
        last_severity IN ('INFO', 'WARNING', 'CRITICAL')
    )
);

CREATE TABLE IF NOT EXISTS notification_schema.alerts (
    id                UUID         PRIMARY KEY,
    event_id          UUID         NOT NULL,
    owner_user_id     UUID         NOT NULL,
    logical_pond_id   UUID         NOT NULL,
    pond_name         VARCHAR(120) NULL,
    device_mac        VARCHAR(17)  NULL,
    alert_source      VARCHAR(24)  NOT NULL,
    event_type        VARCHAR(40)  NOT NULL,
    channel_code      VARCHAR(16)  NULL,
    severity          VARCHAR(16)  NOT NULL,
    message           TEXT         NOT NULL,
    event_occurred_at TIMESTAMPTZ  NOT NULL,
    triggered_at      TIMESTAMPTZ  NOT NULL,
    is_read           BOOLEAN      NOT NULL DEFAULT FALSE,
    read_at           TIMESTAMPTZ  NULL,
    correlation_id    VARCHAR(128) NOT NULL,
    CONSTRAINT uq_alerts_event_id UNIQUE (event_id),
    CONSTRAINT chk_alerts_source CHECK (
        alert_source IN ('THRESHOLD', 'ML_FORECAST', 'OFFLINE')
    ),
    CONSTRAINT chk_alerts_event_type CHECK (
        event_type IN (
            'ThresholdBreached',
            'ThresholdRecovered',
            'DeviceOffline',
            'WaterTrendWarning'
        )
    ),
    CONSTRAINT chk_alerts_channel_code CHECK (
        channel_code IS NULL OR channel_code IN ('PH', 'TDS', 'TEMP', 'LEVEL')
    ),
    CONSTRAINT chk_alerts_severity CHECK (
        severity IN ('INFO', 'WARNING', 'CRITICAL')
    ),
    CONSTRAINT chk_alerts_message_not_blank CHECK (length(trim(message)) > 0),
    CONSTRAINT chk_alerts_correlation_not_blank CHECK (length(trim(correlation_id)) > 0)
);

CREATE INDEX IF NOT EXISTS idx_alerts_owner_triggered
    ON notification_schema.alerts (owner_user_id, triggered_at DESC, id DESC);

CREATE INDEX IF NOT EXISTS idx_alerts_owner_pond_triggered
    ON notification_schema.alerts (owner_user_id, logical_pond_id, triggered_at DESC, id DESC);

CREATE TABLE IF NOT EXISTS notification_schema.notification_deliveries (
    id               UUID         PRIMARY KEY,
    alert_id         UUID         NOT NULL,
    delivery_channel VARCHAR(16)  NOT NULL,
    routing_key      VARCHAR(150) NOT NULL,
    event_type       VARCHAR(100) NOT NULL,
    event_id         UUID         NOT NULL,
    delivery_status  VARCHAR(16)  NOT NULL,
    retry_count      INTEGER      NOT NULL DEFAULT 0,
    max_retries      INTEGER      NOT NULL DEFAULT 3,
    next_retry_at    TIMESTAMPTZ  NOT NULL DEFAULT NOW(),
    last_error       TEXT         NULL,
    sent_at          TIMESTAMPTZ  NULL,
    dlq_published_at TIMESTAMPTZ  NULL,
    created_at       TIMESTAMPTZ  NOT NULL DEFAULT NOW(),
    updated_at       TIMESTAMPTZ  NOT NULL DEFAULT NOW(),
    CONSTRAINT fk_notif_deliveries_alert FOREIGN KEY (alert_id)
        REFERENCES notification_schema.alerts (id) ON DELETE CASCADE,
    CONSTRAINT uq_notif_deliveries_alert_channel UNIQUE (alert_id, delivery_channel),
    CONSTRAINT chk_notif_deliveries_channel CHECK (
        delivery_channel IN ('WEB_PUSH', 'EMAIL', 'MESSAGING')
    ),
    CONSTRAINT chk_notif_deliveries_status CHECK (
        delivery_status IN ('PENDING', 'SENT', 'RETRYING', 'DLQ_FAILED', 'SKIPPED')
    ),
    CONSTRAINT chk_notif_deliveries_retry_count CHECK (retry_count >= 0),
    CONSTRAINT chk_notif_deliveries_max_retries CHECK (max_retries >= 1)
);

CREATE INDEX IF NOT EXISTS idx_notif_deliveries_due
    ON notification_schema.notification_deliveries (next_retry_at ASC, created_at ASC)
    WHERE delivery_status IN ('PENDING', 'RETRYING');

-- Explicit DML & sequence grants for runtime role svc_notification (SRS SW-002).
DO $$
BEGIN
    IF EXISTS (SELECT 1 FROM pg_roles WHERE rolname = 'svc_notification') THEN
        GRANT SELECT, INSERT, UPDATE, DELETE ON TABLE
            notification_schema.processed_events,
            notification_schema.pond_notification_projection,
            notification_schema.user_contact_projection,
            notification_schema.telegram_links,
            notification_schema.telegram_link_tokens,
            notification_schema.telegram_bot_state,
            notification_schema.alert_incident_states,
            notification_schema.alerts,
            notification_schema.notification_deliveries
        TO svc_notification;

        GRANT USAGE, SELECT ON ALL SEQUENCES IN SCHEMA notification_schema
        TO svc_notification;
    END IF;
END $$;

-- Defense-in-depth: revoke any Flyway metadata table in notification_schema from runtime role.
DO $$
DECLARE
    tbl RECORD;
BEGIN
    IF EXISTS (SELECT 1 FROM pg_roles WHERE rolname = 'svc_notification') THEN
        FOR tbl IN
            SELECT tablename
              FROM pg_tables
             WHERE schemaname = 'notification_schema'
               AND tablename LIKE 'flyway%'
        LOOP
            BEGIN
                EXECUTE format(
                    'REVOKE ALL ON TABLE notification_schema.%I FROM svc_notification',
                    tbl.tablename
                );
            EXCEPTION WHEN insufficient_privilege THEN
                NULL;
            END;
        END LOOP;
    END IF;
END $$;
