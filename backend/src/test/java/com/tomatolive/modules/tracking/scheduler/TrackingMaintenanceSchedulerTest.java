package com.tomatolive.modules.tracking.scheduler;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.verify;

import com.tomatolive.modules.tracking.service.OrderTrackingHub;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

@ExtendWith(MockitoExtension.class)
class TrackingMaintenanceSchedulerTest {

    @Mock
    private OrderTrackingHub trackingHub;

    @Test
    void delegatesHeartbeatAndOfflineChecksToHub() {
        TrackingMaintenanceScheduler scheduler = new TrackingMaintenanceScheduler(trackingHub);

        scheduler.sendHeartbeats();
        scheduler.checkOfflineRiders();

        verify(trackingHub).sendHeartbeats();
        verify(trackingHub).checkOfflineRiders();
    }

    @Test
    void containsExceptionsDuringScheduledSweeps() {
        TrackingMaintenanceScheduler scheduler = new TrackingMaintenanceScheduler(trackingHub);
        doThrow(new RuntimeException("heartbeat boom")).when(trackingHub).sendHeartbeats();
        doThrow(new RuntimeException("redis down")).when(trackingHub).checkOfflineRiders();

        assertDoesNotThrow(scheduler::sendHeartbeats);
        assertDoesNotThrow(scheduler::checkOfflineRiders);
    }
}
