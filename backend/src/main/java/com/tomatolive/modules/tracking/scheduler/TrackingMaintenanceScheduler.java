package com.tomatolive.modules.tracking.scheduler;

import com.tomatolive.modules.tracking.service.OrderTrackingHub;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Periodically sends SSE heartbeats and checks Redis presence for active tracked riders only.
 * Never scans all riders or polls PostgreSQL.
 */
@Component
public class TrackingMaintenanceScheduler {

    private static final Logger log = LoggerFactory.getLogger(TrackingMaintenanceScheduler.class);

    private final OrderTrackingHub trackingHub;

    public TrackingMaintenanceScheduler(OrderTrackingHub trackingHub) {
        this.trackingHub = trackingHub;
    }

    @Scheduled(fixedDelayString = "${app.tracking.heartbeat-interval-ms:15000}")
    public void sendHeartbeats() {
        try {
            trackingHub.sendHeartbeats();
        } catch (RuntimeException ex) {
            log.error("Tracking SSE heartbeat sweep failed", ex);
        }
    }

    @Scheduled(fixedDelayString = "${app.tracking.offline-check-interval-ms:10000}")
    public void checkOfflineRiders() {
        try {
            trackingHub.checkOfflineRiders();
        } catch (RuntimeException ex) {
            log.error("Tracking offline-rider check sweep failed", ex);
        }
    }
}
