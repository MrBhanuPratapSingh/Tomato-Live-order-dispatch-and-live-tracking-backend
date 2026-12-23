package com.tomatolive.modules.rider.dto;

import java.time.Instant;
import java.util.UUID;

/**
 * Represents an online rider found via Redis GEO search.
 * Note: location availability does not imply order-assignment availability.
 */
public record NearbyRiderResponse(
        UUID riderId,
        double latitude,
        double longitude,
        double distanceKm,
        Instant lastUpdatedAt
) {
}
