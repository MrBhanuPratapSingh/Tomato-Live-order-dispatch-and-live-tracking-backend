-- M6: Payment-first order acceptance and webhook idempotency tracking

ALTER TABLE orders
    ADD COLUMN payment_status VARCHAR(16) NOT NULL DEFAULT 'PENDING',
    ADD CONSTRAINT chk_orders_payment_status CHECK (payment_status IN ('PENDING', 'PAID'));

CREATE INDEX idx_orders_payment_status ON orders (payment_status);

CREATE TABLE payment_webhook_events (
    id UUID NOT NULL,
    event_id VARCHAR(128) NOT NULL,
    event_type VARCHAR(64) NOT NULL,
    order_id UUID NULL,
    amount NUMERIC(12, 2) NULL,
    processing_status VARCHAR(32) NOT NULL,
    received_at TIMESTAMP NOT NULL,
    processed_at TIMESTAMP NULL,
    CONSTRAINT pk_payment_webhook_events PRIMARY KEY (id),
    CONSTRAINT fk_payment_webhook_events_order FOREIGN KEY (order_id) REFERENCES orders (id),
    CONSTRAINT uk_payment_webhook_events_event_id UNIQUE (event_id),
    CONSTRAINT chk_payment_webhook_events_status CHECK (
        processing_status IN ('RECEIVED', 'PROCESSED', 'IGNORED', 'FAILED')
    ),
    CONSTRAINT chk_payment_webhook_events_amount_non_negative CHECK (amount IS NULL OR amount >= 0)
);

CREATE INDEX idx_payment_webhook_events_order_id ON payment_webhook_events (order_id);
CREATE INDEX idx_payment_webhook_events_status ON payment_webhook_events (processing_status);
CREATE INDEX idx_payment_webhook_events_received_at ON payment_webhook_events (received_at);
