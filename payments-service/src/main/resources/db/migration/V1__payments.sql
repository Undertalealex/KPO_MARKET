-- One account (balance) per user: user_id is the primary key.
-- `version` is the counter used for Compare-And-Swap updates of the balance.
CREATE TABLE accounts (
    user_id    VARCHAR(64)    PRIMARY KEY,
    balance    NUMERIC(19, 2) NOT NULL DEFAULT 0 CHECK (balance >= 0),
    version    BIGINT         NOT NULL DEFAULT 0,
    created_at TIMESTAMPTZ    NOT NULL DEFAULT now(),
    updated_at TIMESTAMPTZ    NOT NULL DEFAULT now()
);

-- Ledger of every balance change (audit trail).
-- order_id is UNIQUE: at most one withdrawal can ever exist per order (last line of defence for exactly-once).
CREATE TABLE account_operations (
    id            UUID PRIMARY KEY,
    user_id       VARCHAR(64)    NOT NULL REFERENCES accounts (user_id),
    type          VARCHAR(16)    NOT NULL CHECK (type IN ('DEPOSIT', 'WITHDRAWAL')),
    amount        NUMERIC(19, 2) NOT NULL CHECK (amount > 0),
    balance_after NUMERIC(19, 2) NOT NULL,
    order_id      UUID UNIQUE,
    created_at    TIMESTAMPTZ    NOT NULL DEFAULT now()
);

CREATE INDEX account_operations_user_idx ON account_operations (user_id, created_at DESC);

-- Outcome of the payment of each order (success or failure). One row per order.
CREATE TABLE payments (
    order_id   UUID PRIMARY KEY,
    user_id    VARCHAR(64)    NOT NULL,
    amount     NUMERIC(19, 2) NOT NULL,
    status     VARCHAR(16)    NOT NULL CHECK (status IN ('SUCCESS', 'FAILED')),
    reason     VARCHAR(64),
    created_at TIMESTAMPTZ    NOT NULL DEFAULT now()
);

-- Transactional inbox: every received message is stored here first (keyed by messageId, so a duplicate
-- delivery is simply ignored), acknowledged to the broker, and processed later by the inbox processor.
CREATE TABLE inbox (
    message_id   UUID PRIMARY KEY,
    event_type   VARCHAR(100) NOT NULL,
    payload      TEXT         NOT NULL,
    received_at  TIMESTAMPTZ  NOT NULL DEFAULT now(),
    processed_at TIMESTAMPTZ
);

CREATE INDEX inbox_unprocessed_idx ON inbox (received_at) WHERE processed_at IS NULL;

-- Transactional outbox for payment results.
CREATE TABLE outbox (
    id           UUID PRIMARY KEY,
    aggregate_id UUID         NOT NULL,
    event_type   VARCHAR(100) NOT NULL,
    exchange     VARCHAR(255) NOT NULL,
    routing_key  VARCHAR(255) NOT NULL,
    payload      TEXT         NOT NULL,
    created_at   TIMESTAMPTZ  NOT NULL DEFAULT now(),
    published_at TIMESTAMPTZ
);

CREATE INDEX outbox_unpublished_idx ON outbox (created_at) WHERE published_at IS NULL;
