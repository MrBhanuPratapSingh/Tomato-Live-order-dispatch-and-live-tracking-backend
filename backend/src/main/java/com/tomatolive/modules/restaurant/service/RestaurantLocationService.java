package com.tomatolive.modules.restaurant.service;

import com.tomatolive.modules.restaurant.dto.RestaurantLocationResponse;
import com.tomatolive.modules.restaurant.dto.UpdateRestaurantLocationRequest;
import com.tomatolive.security.CustomUserDetails;
import java.util.UUID;

/**
 * Manages persistent restaurant pickup coordinates.
 */
public interface RestaurantLocationService {

    RestaurantLocationResponse upsertLocation(
            CustomUserDetails actor,
            UUID restaurantId,
            UpdateRestaurantLocationRequest request
    );
}
