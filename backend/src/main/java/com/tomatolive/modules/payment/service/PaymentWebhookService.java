package com.tomatolive.modules.payment.service;

import com.tomatolive.modules.payment.dto.PaymentWebhookResponse;

/**
 * Verifies and idempotently processes inbound payment webhook events.
 */
public interface PaymentWebhookService {

    PaymentWebhookResponse processWebhook(String signatureHeader, byte[] rawBody);
}
