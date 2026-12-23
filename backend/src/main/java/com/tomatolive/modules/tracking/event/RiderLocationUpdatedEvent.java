package com.tomatolive.modules.tracking.event;

import java.time.Instant;
import java.util.UUID;

/**
 * In-process event signaling that a rider's live GPS coordinates were successfully updated in Redis.
 */
public record RiderLocationUpdatedEvent(
        UUID riderId,
        double latitude,
        double longitude,
        Instant lastUpdatedAt
) {
}
