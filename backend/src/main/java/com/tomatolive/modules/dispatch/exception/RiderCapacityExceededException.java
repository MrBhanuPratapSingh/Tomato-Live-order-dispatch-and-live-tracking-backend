package com.tomatolive.modules.dispatch.exception;

import java.util.UUID;

/**
 * Thrown when a rider has no remaining capacity to accept another order.
 */
public class RiderCapacityExceededException extends RuntimeException {

    public RiderCapacityExceededException(UUID riderId) {
        super("Rider with ID '" + riderId + "' has reached maximum active order capacity.");
    }
}
