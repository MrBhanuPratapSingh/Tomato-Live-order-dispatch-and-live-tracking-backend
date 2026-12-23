package com.tomatolive.modules.order.exception;

import com.tomatolive.modules.order.enums.OrderStatus;

/**
 * Thrown when an attempted order status change violates the order lifecycle state machine.
 */
public class InvalidOrderStatusTransitionException extends RuntimeException {

    public InvalidOrderStatusTransitionException(OrderStatus currentStatus, OrderStatus targetStatus) {
        super("Invalid order status transition from '" + currentStatus + "' to '" + targetStatus + "'.");
    }

    public InvalidOrderStatusTransitionException(String message) {
        super(message);
    }
}
