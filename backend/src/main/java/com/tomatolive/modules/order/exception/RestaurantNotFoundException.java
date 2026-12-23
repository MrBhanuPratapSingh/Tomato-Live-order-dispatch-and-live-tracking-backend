package com.tomatolive.modules.order.exception;

import java.util.UUID;

/**
 * Thrown when the target restaurant account does not exist.
 */
public class RestaurantNotFoundException extends RuntimeException {

    public RestaurantNotFoundException(UUID restaurantId) {
        super("Restaurant with ID '" + restaurantId + "' was not found.");
    }
}
