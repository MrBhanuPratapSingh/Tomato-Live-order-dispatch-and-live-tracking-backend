package com.tomatolive.modules.order.dto;

import com.tomatolive.modules.order.enums.OrderStatus;
import jakarta.validation.constraints.NotNull;

/**
 * Request payload for transitioning an order to a new status.
 * Caller identity and role are always taken from the authenticated JWT principal.
 */
public class UpdateOrderStatusRequest {

    @NotNull(message = "Status is required")
    private OrderStatus status;

    public UpdateOrderStatusRequest() {
    }

    public UpdateOrderStatusRequest(OrderStatus status) {
        this.status = status;
    }

    public OrderStatus getStatus() {
        return status;
    }

    public void setStatus(OrderStatus status) {
        this.status = status;
    }
}
