CREATE TABLE payments (
    id              UUID         PRIMARY KEY,
    user_id         VARCHAR(64)  NOT NULL,
    tenant_id       VARCHAR(64)  NOT NULL,
    order_id        UUID,
    amount_cents    BIGINT       NOT NULL CHECK (amount_cents > 0),
    currency        CHAR(3)      NOT NULL,
    idempotency_key VARCHAR(64)  NOT NULL,
    status          VARCHAR(16)  NOT NULL,
    decline_reason  VARCHAR(100),
    created_at      TIMESTAMPTZ  NOT NULL,
    CONSTRAINT ux_payment_idempotency UNIQUE (user_id, idempotency_key)
);
