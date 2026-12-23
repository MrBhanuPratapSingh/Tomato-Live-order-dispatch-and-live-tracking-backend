package com.tomatolive.modules.tracking.config;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * Configurable parameters for live order tracking, SSE lifecycle, and ETA estimation.
 */
@Component
public class TrackingProperties {

    private final double roadFactor;
    private final double averageSpeedKmh;
    private final int pickupBufferMinutes;
    private final double arrivalThresholdKm;
    private final long sseTimeoutMs;
    private final long heartbeatIntervalMs;
    private final long offlineCheckIntervalMs;

    public TrackingProperties(
            @Value("${app.tracking.eta.road-factor:1.3}") double roadFactor,
            @Value("${app.tracking.eta.average-speed-kmh:25.0}") double averageSpeedKmh,
            @Value("${app.tracking.eta.pickup-buffer-minutes:2}") int pickupBufferMinutes,
            @Value("${app.tracking.eta.arrival-threshold-km:0.1}") double arrivalThresholdKm,
            @Value("${app.tracking.sse-timeout-ms:1800000}") long sseTimeoutMs,
            @Value("${app.tracking.heartbeat-interval-ms:15000}") long heartbeatIntervalMs,
            @Value("${app.tracking.offline-check-interval-ms:10000}") long offlineCheckIntervalMs
    ) {
        if (!Double.isFinite(roadFactor) || roadFactor < 1.0) {
            throw new IllegalStateException("Tracking ETA road factor must be a finite value >= 1.0.");
        }
        if (!Double.isFinite(averageSpeedKmh) || averageSpeedKmh <= 0.0) {
            throw new IllegalStateException("Tracking ETA average speed must be greater than zero.");
        }
        if (pickupBufferMinutes < 0) {
            throw new IllegalStateException("Tracking ETA pickup buffer minutes must be non-negative.");
        }
        if (!Double.isFinite(arrivalThresholdKm) || arrivalThresholdKm < 0.0) {
            throw new IllegalStateException("Tracking ETA arrival threshold must be non-negative.");
        }
        if (sseTimeoutMs <= 0) {
            throw new IllegalStateException("Tracking SSE timeout must be greater than zero milliseconds.");
        }
        if (heartbeatIntervalMs <= 0) {
            throw new IllegalStateException("Tracking heartbeat interval must be greater than zero milliseconds.");
        }
        if (offlineCheckIntervalMs <= 0) {
            throw new IllegalStateException("Tracking offline check interval must be greater than zero milliseconds.");
        }

        this.roadFactor = roadFactor;
        this.averageSpeedKmh = averageSpeedKmh;
        this.pickupBufferMinutes = pickupBufferMinutes;
        this.arrivalThresholdKm = arrivalThresholdKm;
        this.sseTimeoutMs = sseTimeoutMs;
        this.heartbeatIntervalMs = heartbeatIntervalMs;
        this.offlineCheckIntervalMs = offlineCheckIntervalMs;
    }

    public double getRoadFactor() {
        return roadFactor;
    }

    public double getAverageSpeedKmh() {
        return averageSpeedKmh;
    }

    public int getPickupBufferMinutes() {
        return pickupBufferMinutes;
    }

    public double getArrivalThresholdKm() {
        return arrivalThresholdKm;
    }

    public long getSseTimeoutMs() {
        return sseTimeoutMs;
    }

    public long getHeartbeatIntervalMs() {
        return heartbeatIntervalMs;
    }

    public long getOfflineCheckIntervalMs() {
        return offlineCheckIntervalMs;
    }
}
