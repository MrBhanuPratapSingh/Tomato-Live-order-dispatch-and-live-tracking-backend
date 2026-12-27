package com.tomatolive.modules.restaurant.service;

import com.tomatolive.modules.restaurant.dto.RestaurantLocationResponse;
import com.tomatolive.modules.restaurant.dto.RestaurantSummaryResponse;
import com.tomatolive.modules.restaurant.dto.UpdateRestaurantLocationRequest;
import com.tomatolive.security.CustomUserDetails;
import java.util.List;
import java.util.UUID;

/**
 * Manages persistent restaurant pickup coordinates.
 */
public interface RestaurantLocationService {

    List<RestaurantSummaryResponse> listRestaurants();

    RestaurantLocationResponse upsertLocation(
            CustomUserDetails actor,
            UUID restaurantId,
            UpdateRestaurantLocationRequest request
    );
}
