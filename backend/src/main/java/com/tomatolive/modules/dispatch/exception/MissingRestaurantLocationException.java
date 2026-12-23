package com.tomatolive.modules.dispatch.exception;

import java.util.UUID;

/**
 * Thrown when dispatch cannot proceed because the restaurant has no configured pickup location.
 */
public class MissingRestaurantLocationException extends RuntimeException {

    public MissingRestaurantLocationException(UUID restaurantId) {
        super("Restaurant with ID '" + restaurantId + "' does not have a configured pickup location.");
    }
}
