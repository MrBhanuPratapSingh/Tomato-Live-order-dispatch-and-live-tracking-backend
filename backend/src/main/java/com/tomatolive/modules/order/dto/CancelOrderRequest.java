package com.tomatolive.modules.order.dto;

import jakarta.validation.constraints.Size;

/**
 * Optional request body for {@code POST /api/orders/{id}/cancel}.
 * Caller identity and role are always taken from the authenticated JWT principal.
 */
public class CancelOrderRequest {

    @Size(max = 500, message = "Cancellation reason must not exceed 500 characters")
    private String reason;

    public CancelOrderRequest() {
    }

    public CancelOrderRequest(String reason) {
        this.reason = reason;
    }

    public String getReason() {
        return reason;
    }

    public void setReason(String reason) {
        this.reason = reason;
    }
}
