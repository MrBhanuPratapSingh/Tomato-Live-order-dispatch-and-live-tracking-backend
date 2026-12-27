package com.tomatolive.modules.restaurant.dto;

import java.util.UUID;

/**
 * Safe read-only restaurant summary returned to authenticated users for order placement.
 * Intentionally excludes emails, password hashes, and internal account metadata.
 */
public record RestaurantSummaryResponse(
        UUID id,
        String name,
        boolean locationConfigured,
        Double latitude,
        Double longitude
) {
}
