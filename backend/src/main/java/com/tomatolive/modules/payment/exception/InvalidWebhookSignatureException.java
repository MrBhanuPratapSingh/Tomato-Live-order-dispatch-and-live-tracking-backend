package com.tomatolive.modules.payment.exception;

/**
 * Thrown when a payment webhook fails signature verification, secret check, or timestamp validation.
 */
public class InvalidWebhookSignatureException extends RuntimeException {

    public InvalidWebhookSignatureException(String message) {
        super(message);
    }
}
