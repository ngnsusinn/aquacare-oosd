-- V2__add_mqtt_credential_audit_actions.sql
-- Task: OOP-52 [S4-14] | Service: svc-identity | Schema: identity_schema
-- Refs: SRS NFR-SEC-004, contracts/asyncapi.yaml (SensitiveActionPerformed)

ALTER TABLE identity_schema.audit_logs
    DROP CONSTRAINT IF EXISTS chk_audit_logs_action_code,
    ADD CONSTRAINT chk_audit_logs_action_code CHECK (
        action_code IN (
            'LOGIN',
            'MAC_BOUND',
            'MAC_UNBOUND',
            'SENSOR_DISABLED',
            'OTA_RELEASED',
            'OTA_TRIGGERED',
            'SERIAL_PACKED',
            'ORDER_APPROVED',
            'EMERGENCY_FEED',
            'SAFETY_PROFILE_CHANGED',
            'MQTT_CREDENTIAL_ISSUED',
            'MQTT_CREDENTIAL_REISSUED',
            'MQTT_CREDENTIAL_REVOKED'
        )
    );
