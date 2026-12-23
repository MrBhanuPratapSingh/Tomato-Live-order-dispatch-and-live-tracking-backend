-- M4 fix: Persistent restaurant pickup coordinates for dispatch search origin

CREATE TABLE restaurant_locations (
    restaurant_id UUID NOT NULL,
    latitude DOUBLE PRECISION NOT NULL,
    longitude DOUBLE PRECISION NOT NULL,
    updated_at TIMESTAMP NOT NULL,
    CONSTRAINT pk_restaurant_locations PRIMARY KEY (restaurant_id),
    CONSTRAINT fk_restaurant_locations_restaurant FOREIGN KEY (restaurant_id) REFERENCES app_users (id),
    CONSTRAINT chk_restaurant_locations_latitude CHECK (latitude >= -90 AND latitude <= 90),
    CONSTRAINT chk_restaurant_locations_longitude CHECK (longitude >= -180 AND longitude <= 180)
);

CREATE INDEX idx_restaurant_locations_coords ON restaurant_locations (latitude, longitude);
