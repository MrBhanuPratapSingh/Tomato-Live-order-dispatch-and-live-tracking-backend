-- M4: Automatic Rider Dispatch schema

ALTER TABLE orders
    ADD COLUMN assigned_rider_id UUID NULL,
    ADD CONSTRAINT fk_orders_assigned_rider FOREIGN KEY (assigned_rider_id) REFERENCES app_users (id);

CREATE INDEX idx_orders_assigned_rider_id ON orders (assigned_rider_id);

CREATE TABLE rider_dispatch_profiles (
    rider_id UUID NOT NULL,
    max_capacity INT NOT NULL DEFAULT 1,
    active_order_count INT NOT NULL DEFAULT 0,
    updated_at TIMESTAMP NOT NULL,
    CONSTRAINT pk_rider_dispatch_profiles PRIMARY KEY (rider_id),
    CONSTRAINT fk_rider_dispatch_profiles_rider FOREIGN KEY (rider_id) REFERENCES app_users (id),
    CONSTRAINT chk_rider_dispatch_max_capacity_positive CHECK (max_capacity > 0),
    CONSTRAINT chk_rider_dispatch_active_count_bounds CHECK (active_order_count >= 0 AND active_order_count <= max_capacity)
);

CREATE TABLE rider_offers (
    id UUID NOT NULL,
    order_id UUID NOT NULL,
    rider_id UUID NOT NULL,
    status VARCHAR(32) NOT NULL,
    distance_km DOUBLE PRECISION NOT NULL,
    expires_at TIMESTAMP NOT NULL,
    created_at TIMESTAMP NOT NULL,
    responded_at TIMESTAMP NULL,
    version BIGINT NOT NULL DEFAULT 0,
    CONSTRAINT pk_rider_offers PRIMARY KEY (id),
    CONSTRAINT fk_rider_offers_order FOREIGN KEY (order_id) REFERENCES orders (id),
    CONSTRAINT fk_rider_offers_rider FOREIGN KEY (rider_id) REFERENCES app_users (id),
    CONSTRAINT uk_rider_offers_order_rider UNIQUE (order_id, rider_id),
    CONSTRAINT chk_rider_offers_status CHECK (status IN ('PENDING', 'ACCEPTED', 'REJECTED', 'EXPIRED')),
    CONSTRAINT chk_rider_offers_distance_non_negative CHECK (distance_km >= 0)
);

CREATE UNIQUE INDEX uk_rider_offers_one_pending_per_order
    ON rider_offers (order_id)
    WHERE status = 'PENDING';

CREATE UNIQUE INDEX uk_rider_offers_one_accepted_per_order
    ON rider_offers (order_id)
    WHERE status = 'ACCEPTED';

CREATE INDEX idx_rider_offers_rider_status ON rider_offers (rider_id, status);
CREATE INDEX idx_rider_offers_order_status ON rider_offers (order_id, status);
CREATE INDEX idx_rider_offers_pending_expires_at
    ON rider_offers (expires_at)
    WHERE status = 'PENDING';
