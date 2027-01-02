-- Other edits (visibility, thresholds) must not invalidate an outstanding sampling ACK.
ALTER TABLE pond_config_schema.sensor_configs ADD COLUMN mask_watermark TIMESTAMPTZ;
UPDATE pond_config_schema.sensor_configs SET mask_watermark = updated_at
WHERE sync_status = 'PENDING_SYNC';
