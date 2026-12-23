package com.tomatolive.modules.tracking.listener;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.verify;

import com.tomatolive.modules.order.enums.OrderStatus;
import com.tomatolive.modules.tracking.event.OrderRiderAssignedEvent;
import com.tomatolive.modules.tracking.event.OrderStatusChangedEvent;
import com.tomatolive.modules.tracking.event.RiderLocationUpdatedEvent;
import com.tomatolive.modules.tracking.service.OrderTrackingHub;
import java.lang.reflect.Method;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.context.event.EventListener;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

@ExtendWith(MockitoExtension.class)
class TrackingEventListenerTest {

    @Mock
    private OrderTrackingHub trackingHub;

    private TrackingEventListener listener;

    @BeforeEach
    void setUp() {
        listener = new TrackingEventListener(trackingHub);
    }

    @Test
    void delegatesAllThreeEventsToHub() {
        OrderStatusChangedEvent statusEvent = new OrderStatusChangedEvent(UUID.randomUUID(), OrderStatus.READY, Instant.now());
        OrderRiderAssignedEvent assignedEvent = new OrderRiderAssignedEvent(UUID.randomUUID(), UUID.randomUUID(), Instant.now());
        RiderLocationUpdatedEvent locationEvent = new RiderLocationUpdatedEvent(UUID.randomUUID(), 28.6139, 77.2090, Instant.now());

        listener.handleOrderStatusChanged(statusEvent);
        listener.handleOrderRiderAssigned(assignedEvent);
        listener.handleRiderLocationUpdated(locationEvent);

        verify(trackingHub).onOrderStatusChanged(statusEvent);
        verify(trackingHub).onOrderRiderAssigned(assignedEvent);
        verify(trackingHub).onRiderLocationUpdated(locationEvent);
    }

    @Test
    void containsExceptionsFromHubWithoutPropagatingToCallers() {
        OrderStatusChangedEvent statusEvent = new OrderStatusChangedEvent(UUID.randomUUID(), OrderStatus.READY, Instant.now());
        OrderRiderAssignedEvent assignedEvent = new OrderRiderAssignedEvent(UUID.randomUUID(), UUID.randomUUID(), Instant.now());
        RiderLocationUpdatedEvent locationEvent = new RiderLocationUpdatedEvent(UUID.randomUUID(), 28.6139, 77.2090, Instant.now());

        doThrow(new RuntimeException("hub failure")).when(trackingHub).onOrderStatusChanged(statusEvent);
        doThrow(new RuntimeException("hub failure")).when(trackingHub).onOrderRiderAssigned(assignedEvent);
        doThrow(new RuntimeException("hub failure")).when(trackingHub).onRiderLocationUpdated(locationEvent);

        assertDoesNotThrow(() -> listener.handleOrderStatusChanged(statusEvent));
        assertDoesNotThrow(() -> listener.handleOrderRiderAssigned(assignedEvent));
        assertDoesNotThrow(() -> listener.handleRiderLocationUpdated(locationEvent));
    }

    @Test
    void transactionalAnnotationsEnforceAfterCommitWithoutFallbackExecution() throws NoSuchMethodException {
        Method statusMethod = TrackingEventListener.class.getMethod("handleOrderStatusChanged", OrderStatusChangedEvent.class);
        TransactionalEventListener statusAnn = statusMethod.getAnnotation(TransactionalEventListener.class);
        assertNotNull(statusAnn);
        assertEquals(TransactionPhase.AFTER_COMMIT, statusAnn.phase());
        assertFalse(statusAnn.fallbackExecution());

        Method assignedMethod = TrackingEventListener.class.getMethod("handleOrderRiderAssigned", OrderRiderAssignedEvent.class);
        TransactionalEventListener assignedAnn = assignedMethod.getAnnotation(TransactionalEventListener.class);
        assertNotNull(assignedAnn);
        assertEquals(TransactionPhase.AFTER_COMMIT, assignedAnn.phase());
        assertFalse(assignedAnn.fallbackExecution());

        Method locationMethod = TrackingEventListener.class.getMethod("handleRiderLocationUpdated", RiderLocationUpdatedEvent.class);
        assertNotNull(locationMethod.getAnnotation(EventListener.class));
    }
}
