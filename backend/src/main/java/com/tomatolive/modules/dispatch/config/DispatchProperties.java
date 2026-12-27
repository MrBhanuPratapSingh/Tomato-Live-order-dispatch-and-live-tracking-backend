package com.tomatolive.modules.dispatch.config;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * Configurable parameters for automatic rider dispatch.
 */
@Component
public class DispatchProperties {

    private final double searchRadiusKm;
    private final int maxCandidates;
    private final long offerExpirySeconds;
    private final int defaultRiderCapacity;

    public DispatchProperties(
            @Value("${app.dispatch.search-radius-km:5.0}") double searchRadiusKm,
            @Value("${app.dispatch.max-candidates:100}") int maxCandidates,
            @Value("${app.dispatch.offer-expiry-seconds:30}") long offerExpirySeconds,
            @Value("${app.dispatch.default-rider-capacity:1}") int defaultRiderCapacity
    ) {
        if (searchRadiusKm <= 0) {
            throw new IllegalStateException("Dispatch search radius must be greater than zero.");
        }
        if (maxCandidates <= 0) {
            throw new IllegalStateException("Dispatch max candidates must be greater than zero.");
        }
        if (offerExpirySeconds <= 0) {
            throw new IllegalStateException("Dispatch offer expiry must be greater than zero seconds.");
        }
        if (defaultRiderCapacity <= 0) {
            throw new IllegalStateException("Dispatch default rider capacity must be greater than zero.");
        }
        this.searchRadiusKm = searchRadiusKm;
        this.maxCandidates = maxCandidates;
        this.offerExpirySeconds = offerExpirySeconds;
        this.defaultRiderCapacity = defaultRiderCapacity;
    }

    public double getSearchRadiusKm() {
        return searchRadiusKm;
    }

    public int getMaxCandidates() {
        return maxCandidates;
    }

    public long getOfferExpirySeconds() {
        return offerExpirySeconds;
    }

    public int getDefaultRiderCapacity() {
        return defaultRiderCapacity;
    }
}
