package com.tomatolive.modules.restaurant.dto;

import com.tomatolive.modules.restaurant.entity.RestaurantLocation;
import java.time.LocalDateTime;
import java.util.UUID;

/**
 * Response payload representing a restaurant's saved pickup coordinates.
 */
public record RestaurantLocationResponse(
        UUID restaurantId,
        double latitude,
        double longitude,
        LocalDateTime updatedAt
) {
    public static RestaurantLocationResponse from(RestaurantLocation location) {
        return new RestaurantLocationResponse(
                location.getRestaurantId(),
                location.getLatitude(),
                location.getLongitude(),
                location.getUpdatedAt()
        );
    }
}
