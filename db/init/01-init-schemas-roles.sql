-- db/init/01-init-schemas-roles.sql
-- Task: OOP-3 [S1-04] | Refs: SRS CON-MICRO-001, SW-002, SW-ENV-003, NFR-SEC-002
-- Idempotent bootstrap for BOTH Supabase PostgreSQL 15+ and Docker (pgvector/pgvector:pg15).
-- Reads role passwords directly from environment variables via psql \getenv (zero hardcoded secrets).

\set ON_ERROR_STOP on

-- 1. Read 7 service role passwords from environment variables (default empty -> validated in DO block)
\set pwd_identity ''
\set pwd_pond_config ''
\set pwd_iot_device ''
\set pwd_feeding_vision ''
\set pwd_ai_rag ''
\set pwd_commerce_ops ''
\set pwd_notification ''

\getenv pwd_identity DB_PASSWORD_IDENTITY
\getenv pwd_pond_config DB_PASSWORD_POND_CONFIG
\getenv pwd_iot_device DB_PASSWORD_IOT_DEVICE
\getenv pwd_feeding_vision DB_PASSWORD_FEEDING_VISION
\getenv pwd_ai_rag DB_PASSWORD_AI_RAG
\getenv pwd_commerce_ops DB_PASSWORD_COMMERCE_OPS
\getenv pwd_notification DB_PASSWORD_NOTIFICATION

BEGIN;

SELECT count(*) AS loaded_role_passwords
  FROM (VALUES
      (set_config('aquacare.pwd_identity',       :'pwd_identity',       true)),
      (set_config('aquacare.pwd_pond_config',    :'pwd_pond_config',    true)),
      (set_config('aquacare.pwd_iot_device',     :'pwd_iot_device',     true)),
      (set_config('aquacare.pwd_feeding_vision', :'pwd_feeding_vision', true)),
      (set_config('aquacare.pwd_ai_rag',         :'pwd_ai_rag',         true)),
      (set_config('aquacare.pwd_commerce_ops',   :'pwd_commerce_ops',   true)),
      (set_config('aquacare.pwd_notification',   :'pwd_notification',   true))
  ) AS gucs(val);

-- 2. Enable pgvector extension idempotently (matches Supabase 'extensions' schema convention)
DO $$
BEGIN
    IF NOT EXISTS (SELECT 1 FROM pg_extension WHERE extname = 'vector') THEN
        IF NOT EXISTS (SELECT 1 FROM pg_namespace WHERE nspname = 'extensions') THEN
            CREATE SCHEMA extensions;
        END IF;
        CREATE EXTENSION vector WITH SCHEMA extensions;
    END IF;
END $$;

-- 3. Create 7 login roles and 7 isolated schemas (strict SRS SW-002 DML-only privileges)
DO $$
DECLARE
    cfg             RECORD;
    other_role      TEXT;
    v_pwd           TEXT;
    v_db            TEXT := current_database();
    v_vector_schema TEXT;
    all_roles       TEXT[] := ARRAY[
        'svc_identity',
        'svc_pond_config',
        'svc_iot_device',
        'svc_feeding_vision',
        'svc_ai_rag',
        'svc_commerce_ops',
        'svc_notification'
    ];
BEGIN
    SELECT n.nspname
      INTO v_vector_schema
      FROM pg_extension e
      JOIN pg_namespace n ON n.oid = e.extnamespace
     WHERE e.extname = 'vector';

    IF v_vector_schema IS NULL THEN
        RAISE EXCEPTION 'Extension "vector" (pgvector) failed to initialize';
    END IF;

    -- 3.1 Create or update all 7 least-privilege login roles
    FOR cfg IN
        SELECT * FROM (VALUES
            ('svc_identity',       'aquacare.pwd_identity',       'DB_PASSWORD_IDENTITY'),
            ('svc_pond_config',    'aquacare.pwd_pond_config',    'DB_PASSWORD_POND_CONFIG'),
            ('svc_iot_device',     'aquacare.pwd_iot_device',     'DB_PASSWORD_IOT_DEVICE'),
            ('svc_feeding_vision', 'aquacare.pwd_feeding_vision', 'DB_PASSWORD_FEEDING_VISION'),
            ('svc_ai_rag',         'aquacare.pwd_ai_rag',         'DB_PASSWORD_AI_RAG'),
            ('svc_commerce_ops',   'aquacare.pwd_commerce_ops',   'DB_PASSWORD_COMMERCE_OPS'),
            ('svc_notification',   'aquacare.pwd_notification',   'DB_PASSWORD_NOTIFICATION')
        ) AS r(role_name, pwd_guc, env_name)
    LOOP
        -- Strip any trailing CR (\r) if .env was edited on Windows
        v_pwd := regexp_replace(coalesce(current_setting(cfg.pwd_guc, true), ''), E'\\r$', '');
        IF length(trim(v_pwd)) = 0 THEN
            RAISE EXCEPTION 'Missing or empty environment variable % for role %', cfg.env_name, cfg.role_name;
        END IF;

        IF NOT EXISTS (SELECT 1 FROM pg_roles WHERE rolname = cfg.role_name) THEN
            EXECUTE format(
                'CREATE ROLE %I WITH LOGIN NOSUPERUSER NOCREATEDB NOCREATEROLE NOINHERIT PASSWORD %L',
                cfg.role_name, v_pwd
            );
        ELSE
            EXECUTE format(
                'ALTER ROLE %I WITH LOGIN NOSUPERUSER NOCREATEDB NOCREATEROLE NOINHERIT PASSWORD %L',
                cfg.role_name, v_pwd
            );
        END IF;

        BEGIN
            EXECUTE format('GRANT CONNECT ON DATABASE %I TO %I', v_db, cfg.role_name);
        EXCEPTION WHEN insufficient_privilege THEN
            NULL;
        END;

        BEGIN
            EXECUTE format('REVOKE CREATE ON SCHEMA public FROM %I', cfg.role_name);
        EXCEPTION WHEN insufficient_privilege THEN
            NULL;
        END;
    END LOOP;

    -- 3.2 Create 7 isolated schemas and enforce strict SW-002 per-schema grants
    FOR cfg IN
        SELECT * FROM (VALUES
            ('identity_schema',       'svc_identity',       false),
            ('pond_config_schema',    'svc_pond_config',    false),
            ('iot_device_schema',     'svc_iot_device',     false),
            ('feeding_vision_schema', 'svc_feeding_vision', false),
            ('ai_rag_schema',         'svc_ai_rag',         true),
            ('commerce_ops_schema',   'svc_commerce_ops',   false),
            ('notification_schema',   'svc_notification',   false)
        ) AS t(schema_name, role_name, needs_pgvector)
    LOOP
        EXECUTE format('CREATE SCHEMA IF NOT EXISTS %I', cfg.schema_name);
        EXECUTE format('REVOKE ALL ON SCHEMA %I FROM PUBLIC', cfg.schema_name);

        -- Strip Supabase PostgREST roles (anon, authenticated, service_role) from microservice schemas
        FOREACH other_role IN ARRAY ARRAY['anon', 'authenticated', 'service_role'] LOOP
            IF EXISTS (SELECT 1 FROM pg_roles WHERE rolname = other_role) THEN
                EXECUTE format('REVOKE ALL ON SCHEMA %I FROM %I', cfg.schema_name, other_role);
                BEGIN
                    EXECUTE format('REVOKE ALL ON ALL TABLES IN SCHEMA %I FROM %I', cfg.schema_name, other_role);
                    EXECUTE format('REVOKE ALL ON ALL SEQUENCES IN SCHEMA %I FROM %I', cfg.schema_name, other_role);
                EXCEPTION WHEN insufficient_privilege THEN
                    NULL;
                END;
            END IF;
        END LOOP;

        -- Explicitly revoke any cross-schema privileges from the other 6 service roles
        FOREACH other_role IN ARRAY all_roles LOOP
            IF other_role <> cfg.role_name THEN
                EXECUTE format('REVOKE ALL ON SCHEMA %I FROM %I', cfg.schema_name, other_role);
                BEGIN
                    EXECUTE format('REVOKE ALL ON ALL TABLES IN SCHEMA %I FROM %I', cfg.schema_name, other_role);
                    EXECUTE format('REVOKE ALL ON ALL SEQUENCES IN SCHEMA %I FROM %I', cfg.schema_name, other_role);
                EXCEPTION WHEN insufficient_privilege THEN
                    NULL;
                END;
            END IF;
        END LOOP;

        -- Strict SRS SW-002 grant: ONLY USAGE on schema + DML on tables + USAGE/SELECT on sequences (NO CREATE)
        EXECUTE format('REVOKE CREATE ON SCHEMA %I FROM %I', cfg.schema_name, cfg.role_name);
        EXECUTE format('GRANT USAGE ON SCHEMA %I TO %I', cfg.schema_name, cfg.role_name);
        BEGIN
            EXECUTE format(
                'GRANT SELECT, INSERT, UPDATE, DELETE ON ALL TABLES IN SCHEMA %I TO %I',
                cfg.schema_name, cfg.role_name
            );
            EXECUTE format(
                'GRANT USAGE, SELECT ON ALL SEQUENCES IN SCHEMA %I TO %I',
                cfg.schema_name, cfg.role_name
            );
        EXCEPTION WHEN insufficient_privilege THEN
            NULL;
        END;

        -- Automatically grant DML + sequence usage on future tables migrated into this schema
        EXECUTE format(
            'ALTER DEFAULT PRIVILEGES IN SCHEMA %I GRANT SELECT, INSERT, UPDATE, DELETE ON TABLES TO %I',
            cfg.schema_name, cfg.role_name
        );
        EXECUTE format(
            'ALTER DEFAULT PRIVILEGES IN SCHEMA %I GRANT USAGE, SELECT ON SEQUENCES TO %I',
            cfg.schema_name, cfg.role_name
        );

        -- Lock default search_path to own schema (+ pgvector schema only for svc_ai_rag)
        IF cfg.needs_pgvector THEN
            BEGIN
                EXECUTE format('GRANT USAGE ON SCHEMA %I TO %I', v_vector_schema, cfg.role_name);
            EXCEPTION WHEN insufficient_privilege THEN
                NULL;
            END;
            EXECUTE format('ALTER ROLE %I SET search_path = %I, %I', cfg.role_name, cfg.schema_name, v_vector_schema);
        ELSE
            EXECUTE format('ALTER ROLE %I SET search_path = %I', cfg.role_name, cfg.schema_name);
        END IF;
    END LOOP;
END $$;

COMMIT;
