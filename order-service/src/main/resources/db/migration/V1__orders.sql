CREATE TABLE orders (
    id          UUID PRIMARY KEY,
    user_id     VARCHAR(64)    NOT NULL,
    amount      NUMERIC(19, 2) NOT NULL CHECK (amount > 0),
    description VARCHAR(1000)  NOT NULL DEFAULT '',
    status      VARCHAR(16)    NOT NULL CHECK (status IN ('NEW', 'FINISHED', 'CANCELLED')),
    created_at  TIMESTAMPTZ    NOT NULL DEFAULT now(),
    updated_at  TIMESTAMPTZ    NOT NULL DEFAULT now()
);

CREATE INDEX orders_user_idx ON orders (user_id, created_at DESC);

-- Transactional outbox: rows are inserted in the same transaction as the order,
-- and published to RabbitMQ asynchronously by the outbox relay.
CREATE TABLE outbox (
    id           UUID PRIMARY KEY,               -- = messageId of the published message
    aggregate_id UUID         NOT NULL,          -- order id
    event_type   VARCHAR(100) NOT NULL,
    exchange     VARCHAR(255) NOT NULL,
    routing_key  VARCHAR(255) NOT NULL,
    payload      TEXT         NOT NULL,
    created_at   TIMESTAMPTZ  NOT NULL DEFAULT now(),
    published_at TIMESTAMPTZ
);

CREATE INDEX outbox_unpublished_idx ON outbox (created_at) WHERE published_at IS NULL;
