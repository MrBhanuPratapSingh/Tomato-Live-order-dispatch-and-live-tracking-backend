package com.tomatolive.modules.support.config;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

class SupportPropertiesTest {

    @Test
    void defaultsDisableExternalAiAndAllowMissingCredentials() {
        try (AnnotationConfigApplicationContext context = new AnnotationConfigApplicationContext(DefaultConfig.class)) {
            SupportProperties properties = context.getBean(SupportProperties.class);

            assertFalse(properties.isAiEnabled());
            assertFalse(properties.isAiConfigured());
            assertEquals("", properties.getAiApiUrl());
            assertEquals("", properties.getAiApiKey());
            assertEquals("", properties.getAiModel());
            assertEquals(5000L, properties.getAiTimeoutMs());
            assertEquals(20L, properties.getKitchenPrepDelayMinutes());
            assertEquals(5L, properties.getDispatchWaitDelayMinutes());
            assertEquals(10L, properties.getPickupDelayMinutes());
            assertEquals(30L, properties.getDeliveryDelayMinutes());
        }
    }

    @Test
    void isAiConfiguredRequiresEnabledFlagUrlKeyAndModel() {
        assertFalse(new SupportProperties(false, "https://api.example", "fake-key", "model-x", 5000, 20, 5, 10, 30)
                .isAiConfigured());
        assertFalse(new SupportProperties(true, "", "fake-key", "model-x", 5000, 20, 5, 10, 30)
                .isAiConfigured());
        assertFalse(new SupportProperties(true, "https://api.example", "", "model-x", 5000, 20, 5, 10, 30)
                .isAiConfigured());
        assertFalse(new SupportProperties(true, "https://api.example", "fake-key", "  ", 5000, 20, 5, 10, 30)
                .isAiConfigured());

        SupportProperties configured =
                new SupportProperties(true, " https://api.example ", " fake-key ", " model-x ", 8000, 25, 7, 12, 40);
        assertTrue(configured.isAiConfigured());
        assertEquals("https://api.example", configured.getAiApiUrl());
        assertEquals("fake-key", configured.getAiApiKey());
        assertEquals("model-x", configured.getAiModel());
        assertEquals(8000L, configured.getAiTimeoutMs());
        assertEquals(25L, configured.getKitchenPrepDelayMinutes());
        assertEquals(7L, configured.getDispatchWaitDelayMinutes());
        assertEquals(12L, configured.getPickupDelayMinutes());
        assertEquals(40L, configured.getDeliveryDelayMinutes());
    }

    @Test
    void rejectsNonPositiveTimeoutAndThresholds() {
        assertThrows(IllegalStateException.class, () -> new SupportProperties(false, "", "", "", 0, 20, 5, 10, 30));
        assertThrows(IllegalStateException.class, () -> new SupportProperties(false, "", "", "", 5000, 0, 5, 10, 30));
        assertThrows(IllegalStateException.class, () -> new SupportProperties(false, "", "", "", 5000, 20, -1, 10, 30));
        assertThrows(IllegalStateException.class, () -> new SupportProperties(false, "", "", "", 5000, 20, 5, 0, 30));
        assertThrows(IllegalStateException.class, () -> new SupportProperties(false, "", "", "", 5000, 20, 5, 10, 0));
    }

    @Configuration
    static class DefaultConfig {
        @Bean
        SupportProperties supportProperties(
                @Value("${app.support.ai-enabled:false}") boolean aiEnabled,
                @Value("${app.support.ai-api-url:}") String aiApiUrl,
                @Value("${app.support.ai-api-key:}") String aiApiKey,
                @Value("${app.support.ai-model:}") String aiModel,
                @Value("${app.support.ai-timeout-ms:5000}") long aiTimeoutMs,
                @Value("${app.support.kitchen-prep-delay-minutes:20}") long kitchenPrepDelayMinutes,
                @Value("${app.support.dispatch-wait-delay-minutes:5}") long dispatchWaitDelayMinutes,
                @Value("${app.support.pickup-delay-minutes:10}") long pickupDelayMinutes,
                @Value("${app.support.delivery-delay-minutes:30}") long deliveryDelayMinutes
        ) {
            return new SupportProperties(
                    aiEnabled,
                    aiApiUrl,
                    aiApiKey,
                    aiModel,
                    aiTimeoutMs,
                    kitchenPrepDelayMinutes,
                    dispatchWaitDelayMinutes,
                    pickupDelayMinutes,
                    deliveryDelayMinutes
            );
        }
    }
}
