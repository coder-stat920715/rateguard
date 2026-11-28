CREATE TABLE orders (
    id           UUID         PRIMARY KEY,
    user_id      VARCHAR(64)  NOT NULL,
    tenant_id    VARCHAR(64)  NOT NULL,
    description  VARCHAR(200) NOT NULL,
    amount_cents BIGINT       NOT NULL CHECK (amount_cents > 0),
    currency     CHAR(3)      NOT NULL,
    status       VARCHAR(16)  NOT NULL,
    created_at   TIMESTAMPTZ  NOT NULL
);
CREATE INDEX ix_orders_user_created ON orders (user_id, created_at DESC);
