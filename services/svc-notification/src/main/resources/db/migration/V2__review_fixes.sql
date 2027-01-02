-- V2__review_fixes.sql
-- Task: OOP-84 [S4-07] PR #68 review fixes | Service: svc-notification | Schema: notification_schema
-- Fixes: pending alert events for late pond projections (r5121719705), 30-min reminders
-- (r5121719708), occurredAt monotonic ordering (r5121719717), durable DLQ outbox (r5121719712),
-- and per-delivery lease fencing tokens (r5121719723, r5121719727).

CREATE TABLE IF NOT EXISTS notification_schema.pending_alert_events (
    event_id          UUID         PRIMARY KEY,
    pond_id           UUID         NOT NULL,
    event_type        VARCHAR(40)  NOT NULL,
    routing_key       VARCHAR(150) NOT NULL,
    payload           JSONB        NOT NULL,
    correlation_id    VARCHAR(128) NOT NULL,
    event_occurred_at TIMESTAMPTZ  NOT NULL,
    received_at       TIMESTAMPTZ  NOT NULL DEFAULT NOW(),
    last_error        TEXT         NULL,
    CONSTRAINT chk_pending_alert_event_type CHECK (
        event_type IN ('ThresholdBreached', 'ThresholdRecovered', 'DeviceOffline')
    ),
    CONSTRAINT chk_pending_alert_payload_object CHECK (jsonb_typeof(payload) = 'object')
);

CREATE INDEX IF NOT EXISTS idx_pending_alert_events_pond_order
    ON notification_schema.pending_alert_events (pond_id, event_occurred_at ASC, received_at ASC, event_id ASC);

ALTER TABLE notification_schema.alert_incident_states
    ADD COLUMN IF NOT EXISTS last_event_occurred_at TIMESTAMPTZ      NULL,
    ADD COLUMN IF NOT EXISTS next_reminder_at       TIMESTAMPTZ      NULL,
    ADD COLUMN IF NOT EXISTS reminder_count         INTEGER          NOT NULL DEFAULT 0,
    ADD COLUMN IF NOT EXISTS pond_id                UUID             NULL,
    ADD COLUMN IF NOT EXISTS channel_code           VARCHAR(16)      NULL,
    ADD COLUMN IF NOT EXISTS device_mac             VARCHAR(17)      NULL,
    ADD COLUMN IF NOT EXISTS last_value             DOUBLE PRECISION NULL,
    ADD COLUMN IF NOT EXISTS last_min               DOUBLE PRECISION NULL,
    ADD COLUMN IF NOT EXISTS last_max               DOUBLE PRECISION NULL,
    ADD COLUMN IF NOT EXISTS last_correlation_id    VARCHAR(128)     NULL;

UPDATE notification_schema.alert_incident_states
   SET last_event_occurred_at = last_notified_at
 WHERE last_event_occurred_at IS NULL;

ALTER TABLE notification_schema.alert_incident_states
    ALTER COLUMN last_event_occurred_at SET NOT NULL;

CREATE INDEX IF NOT EXISTS idx_alert_incident_reminders_due
    ON notification_schema.alert_incident_states (next_reminder_at ASC)
    WHERE active = TRUE AND next_reminder_at IS NOT NULL;

CREATE INDEX IF NOT EXISTS idx_alert_incident_pond_active
    ON notification_schema.alert_incident_states (pond_id)
    WHERE active = TRUE;

ALTER TABLE notification_schema.notification_deliveries
    ADD COLUMN IF NOT EXISTS lease_token UUID        NULL,
    ADD COLUMN IF NOT EXISTS lease_until TIMESTAMPTZ NULL;

DROP INDEX IF EXISTS notification_schema.idx_notif_deliveries_due;

CREATE INDEX IF NOT EXISTS idx_notif_deliveries_channel_due
    ON notification_schema.notification_deliveries (delivery_channel, next_retry_at ASC, created_at ASC)
    WHERE delivery_status IN ('PENDING', 'RETRYING');

CREATE TABLE IF NOT EXISTS notification_schema.dlq_outbox (
    id             UUID         PRIMARY KEY,
    delivery_id    UUID         NOT NULL,
    exchange_name  VARCHAR(150) NOT NULL,
    routing_key    VARCHAR(150) NOT NULL,
    correlation_id VARCHAR(128) NOT NULL,
    payload        JSONB        NOT NULL,
    status         VARCHAR(16)  NOT NULL DEFAULT 'PENDING',
    retry_count    INTEGER      NOT NULL DEFAULT 0,
    last_error     TEXT         NULL,
    next_retry_at  TIMESTAMPTZ  NOT NULL DEFAULT NOW(),
    created_at     TIMESTAMPTZ  NOT NULL DEFAULT NOW(),
    published_at   TIMESTAMPTZ  NULL,
    CONSTRAINT fk_dlq_outbox_delivery FOREIGN KEY (delivery_id)
        REFERENCES notification_schema.notification_deliveries (id) ON DELETE CASCADE,
    CONSTRAINT uq_dlq_outbox_delivery UNIQUE (delivery_id),
    CONSTRAINT chk_dlq_outbox_status CHECK (status IN ('PENDING', 'PUBLISHED')),
    CONSTRAINT chk_dlq_outbox_retry_count CHECK (retry_count >= 0),
    CONSTRAINT chk_dlq_outbox_payload_object CHECK (jsonb_typeof(payload) = 'object')
);

CREATE INDEX IF NOT EXISTS idx_dlq_outbox_pending_due
    ON notification_schema.dlq_outbox (next_retry_at ASC, created_at ASC)
    WHERE status = 'PENDING';

DO $$
BEGIN
    IF EXISTS (SELECT 1 FROM pg_roles WHERE rolname = 'svc_notification') THEN
        GRANT SELECT, INSERT, UPDATE, DELETE ON TABLE
            notification_schema.pending_alert_events,
            notification_schema.dlq_outbox
        TO svc_notification;
    END IF;
END $$;
