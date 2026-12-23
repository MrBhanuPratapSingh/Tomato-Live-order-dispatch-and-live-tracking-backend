package com.tomatolive.modules.payment.enums;

/**
 * Processing lifecycle state stored for each received payment webhook event.
 */
public enum WebhookProcessingStatus {
    RECEIVED,
    PROCESSED,
    IGNORED,
    FAILED
}
