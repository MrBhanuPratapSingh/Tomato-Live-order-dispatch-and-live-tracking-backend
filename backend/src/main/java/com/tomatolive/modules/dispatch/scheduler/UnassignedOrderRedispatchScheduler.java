package com.tomatolive.modules.dispatch.scheduler;

import com.tomatolive.modules.dispatch.service.DispatchService;
import java.time.Duration;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Periodically re-queues bounded batches of unassigned READY orders that have no active
 * PENDING rider offer so orders skipped due to full capacity, offline riders, or transient
 * broker errors are retried automatically without hot loops.
 */
@Component
public class UnassignedOrderRedispatchScheduler {

    private static final Logger log = LoggerFactory.getLogger(UnassignedOrderRedispatchScheduler.class);

    private final DispatchService dispatchService;
    private final int batchSize;
    private final Duration cooldown;

    public UnassignedOrderRedispatchScheduler(
            DispatchService dispatchService,
            @Value("${app.dispatch.redispatch-batch-size:50}") int batchSize,
            @Value("${app.dispatch.redispatch-cooldown-seconds:15}") long cooldownSeconds
    ) {
        if (batchSize <= 0) {
            throw new IllegalStateException("Dispatch redispatch batch size must be greater than zero.");
        }
        if (cooldownSeconds < 0) {
            throw new IllegalStateException("Dispatch redispatch cooldown must not be negative.");
        }
        this.dispatchService = dispatchService;
        this.batchSize = batchSize;
        this.cooldown = Duration.ofSeconds(cooldownSeconds);
    }

    @Scheduled(fixedDelayString = "${app.dispatch.redispatch-interval-ms:15000}")
    public void sweepUnassignedReadyOrders() {
        try {
            dispatchService.requeueUnassignedReadyOrders(batchSize, cooldown);
        } catch (RuntimeException ex) {
            log.error("Unassigned READY order redispatch sweep failed", ex);
        }
    }
}
