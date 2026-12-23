package com.tomatolive.modules.order.exception;

import java.util.UUID;

/**
 * Thrown when the requested order does not exist.
 */
public class OrderNotFoundException extends RuntimeException {

    public OrderNotFoundException(UUID orderId) {
        super("Order with ID '" + orderId + "' was not found.");
    }

    public OrderNotFoundException(String message) {
        super(message);
    }
}
