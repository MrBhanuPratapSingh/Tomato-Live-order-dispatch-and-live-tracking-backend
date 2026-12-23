package com.tomatolive.modules.order.exception;

import java.util.UUID;

/**
 * Thrown when the specified restaurant ID does not belong to a user with the RESTAURANT role.
 */
public class InvalidRestaurantException extends RuntimeException {

    public InvalidRestaurantException(UUID restaurantId) {
        super("User with ID '" + restaurantId + "' is not a restaurant account.");
    }
}
