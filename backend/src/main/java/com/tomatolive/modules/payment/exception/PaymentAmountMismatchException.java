package com.tomatolive.modules.payment.exception;

import java.math.BigDecimal;
import java.util.UUID;

/**
 * Thrown when a payment webhook amount does not match the order's total amount.
 */
public class PaymentAmountMismatchException extends RuntimeException {

    public PaymentAmountMismatchException(UUID orderId, BigDecimal expected, BigDecimal received) {
        super("Payment amount " + received + " does not match order " + orderId + " total " + expected + ".");
    }
}
