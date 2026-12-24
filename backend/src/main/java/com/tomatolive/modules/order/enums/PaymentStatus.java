package com.tomatolive.modules.order.enums;

/**
 * Payment verification status for a customer order.
 */
public enum PaymentStatus {
    PENDING,
    PAID,
    /**
     * Set when an already-PAID order is cancelled. Indicates a refund still requires
     * manual or provider processing and has NOT been completed.
     */
    REFUND_PENDING
}
