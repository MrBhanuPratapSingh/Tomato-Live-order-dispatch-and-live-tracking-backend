package com.tomatolive.modules.dispatch.messaging;

import com.tomatolive.modules.dispatch.event.RiderCapacityReleasedEvent;
import com.tomatolive.modules.dispatch.service.DispatchService;
import com.tomatolive.modules.order.enums.OrderStatus;
import com.tomatolive.modules.tracking.event.OrderStatusChangedEvent;
import java.time.Duration;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

/**
 * Triggers bounded automatic redispatch after a DELIVERED transaction commits or after
 * cancelling an assigned order atomically releases one unit of rider capacity.
 * Never assigns riders directly and never fails the originating order API call.
 */
@Component
public class CapacityReleaseRedispatchListener {

    private static final Logger log = LoggerFactory.getLogger(CapacityReleaseRedispatchListener.class);

    private final DispatchService dispatchService;
    private final int batchSize;

    public CapacityReleaseRedispatchListener(
            DispatchService dispatchService,
            @Value("${app.dispatch.capacity-release-batch-size:20}") int batchSize
    ) {
        if (batchSize <= 0) {
            throw new IllegalStateException("Capacity release redispatch batch size must be greater than zero.");
        }
        this.dispatchService = dispatchService;
        this.batchSize = batchSize;
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    public void onOrderStatusChanged(OrderStatusChangedEvent event) {
        if (event == null || event.status() != OrderStatus.DELIVERED) {
            return;
        }
        triggerRedispatch("delivered", event.orderId());
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    public void onRiderCapacityReleased(RiderCapacityReleasedEvent event) {
        if (event == null || event.riderId() == null) {
            return;
        }
        triggerRedispatch("cancelled", event.orderId());
    }

    private void triggerRedispatch(String cause, Object orderId) {
        try {
            // Bypass per-order cooldown because rider capacity just became available;
            // still strictly bounded by batchSize and guarded by DB uniqueness/locks in processOrderReady().
            dispatchService.requeueUnassignedReadyOrders(batchSize, Duration.ZERO);
        } catch (RuntimeException ex) {
            log.error("Failed to trigger capacity-release redispatch after {} orderId={}",
                    cause, orderId, ex);
        }
    }
}
