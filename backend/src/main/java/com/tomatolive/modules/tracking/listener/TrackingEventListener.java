package com.tomatolive.modules.tracking.listener;

import com.tomatolive.modules.tracking.event.OrderRiderAssignedEvent;
import com.tomatolive.modules.tracking.event.OrderStatusChangedEvent;
import com.tomatolive.modules.tracking.event.RiderLocationUpdatedEvent;
import com.tomatolive.modules.tracking.service.OrderTrackingHub;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

/**
 * Forwards in-process tracking events to {@link OrderTrackingHub}.
 * Transactional events use {@code AFTER_COMMIT} without fallback execution so uncommitted
 * or rolled-back changes are never pushed to subscribers. All listener failures are contained.
 */
@Component
public class TrackingEventListener {

    private static final Logger log = LoggerFactory.getLogger(TrackingEventListener.class);

    private final OrderTrackingHub trackingHub;

    public TrackingEventListener(OrderTrackingHub trackingHub) {
        this.trackingHub = trackingHub;
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = false)
    public void handleOrderStatusChanged(OrderStatusChangedEvent event) {
        try {
            trackingHub.onOrderStatusChanged(event);
        } catch (RuntimeException ex) {
            log.error("Failed to propagate OrderStatusChangedEvent for orderId={}",
                    event != null ? event.orderId() : null, ex);
        }
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = false)
    public void handleOrderRiderAssigned(OrderRiderAssignedEvent event) {
        try {
            trackingHub.onOrderRiderAssigned(event);
        } catch (RuntimeException ex) {
            log.error("Failed to propagate OrderRiderAssignedEvent for orderId={} riderId={}",
                    event != null ? event.orderId() : null,
                    event != null ? event.riderId() : null,
                    ex);
        }
    }

    @EventListener
    public void handleRiderLocationUpdated(RiderLocationUpdatedEvent event) {
        try {
            trackingHub.onRiderLocationUpdated(event);
        } catch (RuntimeException ex) {
            log.error("Failed to propagate RiderLocationUpdatedEvent for riderId={}",
                    event != null ? event.riderId() : null, ex);
        }
    }
}
