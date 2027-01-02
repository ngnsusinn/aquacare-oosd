-- V6__notification_pond_sync_state.sql
-- Task: OOP-84 [S4-07] | Service: svc-pond-config | Schema: pond_config_schema
-- Tracks one-time backfill events so ponds created before OOP-84 synchronize owner, name, and
-- per-channel notifyChannels into svc-notification (V-36, QD-03-02).

INSERT INTO pond_config_schema.projection_sync_state (sync_name, completed_at)
VALUES ('notification_pond_projection_v1', NULL)
ON CONFLICT (sync_name) DO NOTHING;
