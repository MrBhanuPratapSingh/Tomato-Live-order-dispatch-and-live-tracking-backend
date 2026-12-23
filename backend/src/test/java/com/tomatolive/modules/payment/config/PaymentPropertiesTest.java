package com.tomatolive.modules.payment.config;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class PaymentPropertiesTest {

    @Test
    void detectsBlankAndConfiguredWebhookSecret() {
        PaymentProperties unconfigured = new PaymentProperties("", 300);
        assertFalse(unconfigured.isWebhookSecretConfigured());
        assertEquals("", unconfigured.getWebhookSecret());
        assertEquals(300L, unconfigured.getWebhookToleranceSeconds());

        PaymentProperties configured = new PaymentProperties("test-webhook-secret", 180);
        assertTrue(configured.isWebhookSecretConfigured());
        assertEquals("test-webhook-secret", configured.getWebhookSecret());
        assertEquals(180L, configured.getWebhookToleranceSeconds());
    }

    @Test
    void rejectsNonPositiveTolerance() {
        assertThrows(IllegalStateException.class, () -> new PaymentProperties("test-secret", 0));
        assertThrows(IllegalStateException.class, () -> new PaymentProperties("test-secret", -10));
    }
}
