-- V1__create_commerce_ops_tables.sql
-- Task: OOP-88 [S4-11] | Service: svc-commerce-ops | Schema: commerce_ops_schema
-- Refs: SRS FR-COM-001, SRS B.2 ERD, SRS SW-002, V-46, contracts/openapi.yaml v0.2.6

CREATE TABLE IF NOT EXISTS commerce_ops_schema.hardware_packages (
    id              UUID           PRIMARY KEY,
    package_code    VARCHAR(64)    NOT NULL,
    name            VARCHAR(200)   NOT NULL,
    description     TEXT           NOT NULL DEFAULT '',
    specs           JSONB          NOT NULL DEFAULT '[]'::jsonb,
    warranty_months INTEGER        NOT NULL DEFAULT 12,
    unit_price      NUMERIC(14, 2) NOT NULL,
    stock_qty       INTEGER        NOT NULL,
    is_active       BOOLEAN        NOT NULL DEFAULT TRUE,
    created_at      TIMESTAMPTZ    NOT NULL DEFAULT NOW(),
    updated_at      TIMESTAMPTZ    NOT NULL DEFAULT NOW(),
    CONSTRAINT uq_hardware_packages_code UNIQUE (package_code),
    CONSTRAINT chk_hardware_packages_code_not_blank CHECK (length(trim(package_code)) > 0),
    CONSTRAINT chk_hardware_packages_name_not_blank CHECK (length(trim(name)) > 0),
    CONSTRAINT chk_hardware_packages_specs_array CHECK (jsonb_typeof(specs) = 'array'),
    CONSTRAINT chk_hardware_packages_warranty_non_negative CHECK (warranty_months >= 0),
    CONSTRAINT chk_hardware_packages_price_non_negative CHECK (unit_price >= 0),
    CONSTRAINT chk_hardware_packages_stock_non_negative CHECK (stock_qty >= 0)
);

CREATE INDEX IF NOT EXISTS idx_hardware_packages_active_code
    ON commerce_ops_schema.hardware_packages (is_active, package_code ASC);

CREATE SEQUENCE IF NOT EXISTS commerce_ops_schema.order_code_seq
    START WITH 1
    INCREMENT BY 1
    NO MINVALUE
    NO MAXVALUE
    CACHE 1;

CREATE TABLE IF NOT EXISTS commerce_ops_schema.orders (
    id                  UUID           PRIMARY KEY,
    order_code          VARCHAR(32)    NOT NULL,
    logical_customer_id UUID           NOT NULL,
    order_status        VARCHAR(32)    NOT NULL,
    recipient_name      VARCHAR(120)   NOT NULL,
    recipient_phone     VARCHAR(20)    NOT NULL,
    shipping_address    VARCHAR(500)   NOT NULL,
    payment_method      VARCHAR(32)    NOT NULL,
    notes               VARCHAR(1000)  NULL,
    cancel_reason       VARCHAR(500)   NULL,
    total_amount        NUMERIC(14, 2) NOT NULL,
    created_at          TIMESTAMPTZ    NOT NULL DEFAULT NOW(),
    updated_at          TIMESTAMPTZ    NOT NULL DEFAULT NOW(),
    cancelled_at        TIMESTAMPTZ    NULL,
    CONSTRAINT uq_orders_order_code UNIQUE (order_code),
    CONSTRAINT chk_orders_status CHECK (
        order_status IN ('PENDING', 'APPROVED', 'PACKED', 'DELIVERING', 'INSTALLED', 'CANCELLED')
    ),
    CONSTRAINT chk_orders_recipient_name_not_blank CHECK (length(trim(recipient_name)) > 0),
    CONSTRAINT chk_orders_recipient_phone_not_blank CHECK (length(trim(recipient_phone)) > 0),
    CONSTRAINT chk_orders_shipping_address_not_blank CHECK (length(trim(shipping_address)) > 0),
    CONSTRAINT chk_orders_payment_method CHECK (
        payment_method IN ('COD', 'BANK_TRANSFER')
    ),
    CONSTRAINT chk_orders_total_non_negative CHECK (total_amount >= 0)
);

CREATE INDEX IF NOT EXISTS idx_orders_customer_created
    ON commerce_ops_schema.orders (logical_customer_id, created_at DESC, id DESC);

CREATE INDEX IF NOT EXISTS idx_orders_created
    ON commerce_ops_schema.orders (created_at DESC, id DESC);

CREATE TABLE IF NOT EXISTS commerce_ops_schema.order_items (
    id           UUID           PRIMARY KEY,
    order_id     UUID           NOT NULL,
    package_id   UUID           NOT NULL,
    package_code VARCHAR(64)    NOT NULL,
    package_name VARCHAR(200)   NOT NULL,
    unit_price   NUMERIC(14, 2) NOT NULL,
    quantity     INTEGER        NOT NULL,
    line_total   NUMERIC(14, 2) NOT NULL,
    CONSTRAINT fk_order_items_order FOREIGN KEY (order_id)
        REFERENCES commerce_ops_schema.orders (id) ON DELETE CASCADE,
    CONSTRAINT fk_order_items_package FOREIGN KEY (package_id)
        REFERENCES commerce_ops_schema.hardware_packages (id),
    CONSTRAINT uq_order_items_order_package UNIQUE (order_id, package_id),
    CONSTRAINT chk_order_items_unit_price_non_negative CHECK (unit_price >= 0),
    CONSTRAINT chk_order_items_quantity_positive CHECK (quantity >= 1),
    CONSTRAINT chk_order_items_line_total_non_negative CHECK (line_total >= 0)
);

CREATE INDEX IF NOT EXISTS idx_order_items_order_id
    ON commerce_ops_schema.order_items (order_id);

CREATE TABLE IF NOT EXISTS commerce_ops_schema.order_idempotency_keys (
    idempotency_key UUID        NOT NULL,
    actor_user_id   UUID        NOT NULL,
    operation       VARCHAR(32) NOT NULL,
    request_hash    VARCHAR(64) NOT NULL,
    order_id        UUID        NOT NULL,
    response_status INTEGER     NOT NULL,
    created_at      TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    CONSTRAINT pk_order_idempotency_keys PRIMARY KEY (idempotency_key, actor_user_id, operation),
    CONSTRAINT fk_order_idempotency_order FOREIGN KEY (order_id)
        REFERENCES commerce_ops_schema.orders (id) ON DELETE CASCADE,
    CONSTRAINT chk_order_idempotency_operation CHECK (
        operation IN ('CREATE_ORDER', 'CANCEL_ORDER')
    )
);

CREATE INDEX IF NOT EXISTS idx_order_idempotency_order_id
    ON commerce_ops_schema.order_idempotency_keys (order_id);

-- Explicit DML & sequence grants for least-privilege runtime role svc_commerce_ops (SRS SW-002).
DO $$
BEGIN
    IF EXISTS (SELECT 1 FROM pg_roles WHERE rolname = 'svc_commerce_ops') THEN
        GRANT SELECT, INSERT, UPDATE, DELETE ON TABLE
            commerce_ops_schema.hardware_packages,
            commerce_ops_schema.orders,
            commerce_ops_schema.order_items,
            commerce_ops_schema.order_idempotency_keys
        TO svc_commerce_ops;

        GRANT USAGE, SELECT ON SEQUENCE commerce_ops_schema.order_code_seq
        TO svc_commerce_ops;

        GRANT USAGE, SELECT ON ALL SEQUENCES IN SCHEMA commerce_ops_schema
        TO svc_commerce_ops;
    END IF;
END $$;

-- Defense-in-depth: revoke any Flyway metadata table in commerce_ops_schema from runtime role.
DO $$
DECLARE
    tbl RECORD;
BEGIN
    IF EXISTS (SELECT 1 FROM pg_roles WHERE rolname = 'svc_commerce_ops') THEN
        FOR tbl IN
            SELECT tablename
              FROM pg_tables
             WHERE schemaname = 'commerce_ops_schema'
               AND tablename LIKE 'flyway%'
        LOOP
            BEGIN
                EXECUTE format(
                    'REVOKE ALL ON TABLE commerce_ops_schema.%I FROM svc_commerce_ops',
                    tbl.tablename
                );
            EXCEPTION WHEN insufficient_privilege THEN
                NULL;
            END;
        END LOOP;
    END IF;
END $$;
