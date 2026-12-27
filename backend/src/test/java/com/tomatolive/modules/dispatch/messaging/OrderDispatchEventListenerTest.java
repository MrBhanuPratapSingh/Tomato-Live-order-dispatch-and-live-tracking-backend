package com.tomatolive.modules.dispatch.messaging;

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

import com.tomatolive.modules.dispatch.event.OrderReadyEvent;
import com.tomatolive.modules.dispatch.exception.MissingRestaurantLocationException;
import com.tomatolive.modules.dispatch.service.DispatchService;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.amqp.AmqpRejectAndDontRequeueException;

@ExtendWith(MockitoExtension.class)
class OrderDispatchEventListenerTest {

    @Mock
    private DispatchService dispatchService;

    @Test
    void delegatesValidOrderReadyEventToDispatchService() {
        OrderDispatchEventListener listener = new OrderDispatchEventListener(dispatchService);
        OrderReadyEvent event = new OrderReadyEvent(UUID.randomUUID(), UUID.randomUUID(), 28.6139, 77.2090, Instant.now());

        listener.handleOrderReady(event);

        verify(dispatchService).processOrderReady(event);
    }

    @Test
    void duplicateOrderReadyEventIsSafelyDelegatedToIdempotentService() {
        OrderDispatchEventListener listener = new OrderDispatchEventListener(dispatchService);
        OrderReadyEvent event = new OrderReadyEvent(UUID.randomUUID(), UUID.randomUUID(), 28.6139, 77.2090, Instant.now());

        listener.handleOrderReady(event);
        listener.handleOrderReady(event);

        verify(dispatchService, times(2)).processOrderReady(event);
    }

    @Test
    void ignoresNullOrMalformedEvent() {
        OrderDispatchEventListener listener = new OrderDispatchEventListener(dispatchService);

        listener.handleOrderReady(null);
        listener.handleOrderReady(new OrderReadyEvent(null, UUID.randomUUID(), 28.6139, 77.2090, Instant.now()));

        verifyNoInteractions(dispatchService);
    }

    @Test
    void permanentMissingRestaurantLocationFailureRejectsWithoutRequeue() {
        OrderDispatchEventListener listener = new OrderDispatchEventListener(dispatchService);
        UUID restaurantId = UUID.randomUUID();
        OrderReadyEvent event = new OrderReadyEvent(UUID.randomUUID(), restaurantId, 28.6139, 77.2090, Instant.now());
        doThrow(new MissingRestaurantLocationException(restaurantId)).when(dispatchService).processOrderReady(event);

        assertThrows(AmqpRejectAndDontRequeueException.class, () -> listener.handleOrderReady(event));
    }

    @Test
    void permanentIllegalArgumentFailureRejectsWithoutRequeue() {
        OrderDispatchEventListener listener = new OrderDispatchEventListener(dispatchService);
        OrderReadyEvent event = new OrderReadyEvent(UUID.randomUUID(), UUID.randomUUID(), 28.6139, 77.2090, Instant.now());
        doThrow(new IllegalArgumentException("invalid coordinates")).when(dispatchService).processOrderReady(event);

        assertThrows(AmqpRejectAndDontRequeueException.class, () -> listener.handleOrderReady(event));
    }

    @Test
    void rethrowsProcessingFailureForRetryOrDeadLettering() {
        OrderDispatchEventListener listener = new OrderDispatchEventListener(dispatchService);
        OrderReadyEvent event = new OrderReadyEvent(UUID.randomUUID(), UUID.randomUUID(), 28.6139, 77.2090, Instant.now());
        doThrow(new RuntimeException("transient db error")).when(dispatchService).processOrderReady(event);

        assertThrows(RuntimeException.class, () -> listener.handleOrderReady(event));
    }
}
