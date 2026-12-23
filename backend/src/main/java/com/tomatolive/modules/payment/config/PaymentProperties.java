package com.tomatolive.modules.payment.config;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * Strongly typed configuration for payment webhook signature verification and replay protection.
 * The webhook signing secret must be supplied via {@code PAYMENT_WEBHOOK_SECRET} and is never hardcoded.
 */
@Component
public class PaymentProperties {

    private final String webhookSecret;
    private final long webhookToleranceSeconds;

    public PaymentProperties(
            @Value("${app.payment.webhook-secret:}") String webhookSecret,
            @Value("${app.payment.webhook-tolerance-seconds:300}") long webhookToleranceSeconds
    ) {
        if (webhookToleranceSeconds <= 0) {
            throw new IllegalStateException("Payment webhook tolerance must be greater than zero seconds.");
        }
        this.webhookSecret = webhookSecret != null ? webhookSecret : "";
        this.webhookToleranceSeconds = webhookToleranceSeconds;
    }

    public String getWebhookSecret() {
        return webhookSecret;
    }

    public boolean isWebhookSecretConfigured() {
        return !webhookSecret.isBlank();
    }

    public long getWebhookToleranceSeconds() {
        return webhookToleranceSeconds;
    }
}
