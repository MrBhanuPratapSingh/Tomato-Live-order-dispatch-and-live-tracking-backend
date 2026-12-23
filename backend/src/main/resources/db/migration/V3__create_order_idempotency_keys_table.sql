CREATE TABLE order_idempotency_keys (
    id UUID NOT NULL,
    customer_id UUID NOT NULL,
    idempotency_key VARCHAR(128) NOT NULL,
    request_hash VARCHAR(64) NOT NULL,
    order_id UUID NOT NULL,
    created_at TIMESTAMP NOT NULL,
    CONSTRAINT pk_order_idempotency_keys PRIMARY KEY (id),
    CONSTRAINT fk_order_idempotency_customer FOREIGN KEY (customer_id) REFERENCES app_users (id),
    CONSTRAINT fk_order_idempotency_order FOREIGN KEY (order_id) REFERENCES orders (id),
    CONSTRAINT uk_order_idempotency_customer_key UNIQUE (customer_id, idempotency_key)
);

CREATE INDEX idx_order_idempotency_customer_id ON order_idempotency_keys (customer_id);
