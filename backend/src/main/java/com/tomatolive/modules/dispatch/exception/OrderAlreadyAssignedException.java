package com.tomatolive.modules.dispatch.exception;

import java.util.UUID;

/**
 * Thrown when attempting to assign an order that is already assigned to another rider.
 */
public class OrderAlreadyAssignedException extends RuntimeException {

    public OrderAlreadyAssignedException(UUID orderId) {
        super("Order with ID '" + orderId + "' is already assigned to a rider.");
    }
}
