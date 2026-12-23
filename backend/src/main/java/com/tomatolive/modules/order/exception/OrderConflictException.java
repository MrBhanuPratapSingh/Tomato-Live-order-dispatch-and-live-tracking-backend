package com.tomatolive.modules.order.exception;

/**
 * Thrown when a concurrent modification prevents updating an order status (optimistic lock conflict).
 */
public class OrderConflictException extends RuntimeException {

    public OrderConflictException(Throwable cause) {
        super("Order was modified concurrently by another request. Please retry.", cause);
    }
}
