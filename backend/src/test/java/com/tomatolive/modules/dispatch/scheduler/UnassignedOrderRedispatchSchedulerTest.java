package com.tomatolive.modules.dispatch.scheduler;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

import com.tomatolive.modules.dispatch.service.DispatchService;
import java.time.Duration;
import org.junit.jupiter.api.Test;

class UnassignedOrderRedispatchSchedulerTest {

    @Test
    void delegatesToDispatchServiceWithConfiguredBatchSizeAndCooldown() {
        DispatchService dispatchService = mock(DispatchService.class);
        UnassignedOrderRedispatchScheduler scheduler =
                new UnassignedOrderRedispatchScheduler(dispatchService, 50, 15);

        scheduler.sweepUnassignedReadyOrders();

        verify(dispatchService).requeueUnassignedReadyOrders(50, Duration.ofSeconds(15));
    }

    @Test
    void isolatesRuntimeExceptionsFromScheduler() {
        DispatchService dispatchService = mock(DispatchService.class);
        doThrow(new IllegalStateException("DB hiccup"))
                .when(dispatchService).requeueUnassignedReadyOrders(50, Duration.ofSeconds(15));
        UnassignedOrderRedispatchScheduler scheduler =
                new UnassignedOrderRedispatchScheduler(dispatchService, 50, 15);

        assertDoesNotThrow(scheduler::sweepUnassignedReadyOrders);
    }
}
