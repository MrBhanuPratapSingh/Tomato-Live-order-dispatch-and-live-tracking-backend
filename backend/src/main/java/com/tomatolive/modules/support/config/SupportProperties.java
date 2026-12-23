package com.tomatolive.modules.support.config;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * Strongly typed configuration for hybrid AI-powered customer support.
 * External LLM integration is optional and disabled by default; API credentials
 * must be supplied via environment variables and are never hardcoded or logged.
 */
@Component
public class SupportProperties {

    private final boolean aiEnabled;
    private final String aiApiUrl;
    private final String aiApiKey;
    private final String aiModel;
    private final long aiTimeoutMs;
    private final long kitchenPrepDelayMinutes;
    private final long dispatchWaitDelayMinutes;
    private final long pickupDelayMinutes;
    private final long deliveryDelayMinutes;

    public SupportProperties(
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
        if (aiTimeoutMs <= 0) {
            throw new IllegalStateException("Support AI timeout must be greater than zero milliseconds.");
        }
        if (kitchenPrepDelayMinutes <= 0) {
            throw new IllegalStateException("Kitchen prep delay threshold must be greater than zero minutes.");
        }
        if (dispatchWaitDelayMinutes <= 0) {
            throw new IllegalStateException("Dispatch wait delay threshold must be greater than zero minutes.");
        }
        if (pickupDelayMinutes <= 0) {
            throw new IllegalStateException("Pickup delay threshold must be greater than zero minutes.");
        }
        if (deliveryDelayMinutes <= 0) {
            throw new IllegalStateException("Delivery delay threshold must be greater than zero minutes.");
        }

        this.aiEnabled = aiEnabled;
        this.aiApiUrl = aiApiUrl != null ? aiApiUrl.trim() : "";
        this.aiApiKey = aiApiKey != null ? aiApiKey.trim() : "";
        this.aiModel = aiModel != null ? aiModel.trim() : "";
        this.aiTimeoutMs = aiTimeoutMs;
        this.kitchenPrepDelayMinutes = kitchenPrepDelayMinutes;
        this.dispatchWaitDelayMinutes = dispatchWaitDelayMinutes;
        this.pickupDelayMinutes = pickupDelayMinutes;
        this.deliveryDelayMinutes = deliveryDelayMinutes;
    }

    public boolean isAiEnabled() {
        return aiEnabled;
    }

    /**
     * Returns true only when external AI is explicitly enabled and all required settings are present.
     */
    public boolean isAiConfigured() {
        return aiEnabled && !aiApiUrl.isEmpty() && !aiApiKey.isEmpty() && !aiModel.isEmpty();
    }

    public String getAiApiUrl() {
        return aiApiUrl;
    }

    public String getAiApiKey() {
        return aiApiKey;
    }

    public String getAiModel() {
        return aiModel;
    }

    public long getAiTimeoutMs() {
        return aiTimeoutMs;
    }

    public long getKitchenPrepDelayMinutes() {
        return kitchenPrepDelayMinutes;
    }

    public long getDispatchWaitDelayMinutes() {
        return dispatchWaitDelayMinutes;
    }

    public long getPickupDelayMinutes() {
        return pickupDelayMinutes;
    }

    public long getDeliveryDelayMinutes() {
        return deliveryDelayMinutes;
    }
}
