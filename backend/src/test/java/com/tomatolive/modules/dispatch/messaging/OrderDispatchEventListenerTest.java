package com.tomatolive.modules.dispatch.messaging;

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

import com.tomatolive.modules.dispatch.event.OrderReadyEvent;
import com.tomatolive.modules.dispatch.service.DispatchService;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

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
    void ignoresNullOrMalformedEvent() {
        OrderDispatchEventListener listener = new OrderDispatchEventListener(dispatchService);

        listener.handleOrderReady(null);
        listener.handleOrderReady(new OrderReadyEvent(null, UUID.randomUUID(), 28.6139, 77.2090, Instant.now()));

        verifyNoInteractions(dispatchService);
    }

    @Test
    void rethrowsProcessingFailureForRetryOrDeadLettering() {
        OrderDispatchEventListener listener = new OrderDispatchEventListener(dispatchService);
        OrderReadyEvent event = new OrderReadyEvent(UUID.randomUUID(), UUID.randomUUID(), 28.6139, 77.2090, Instant.now());
        doThrow(new RuntimeException("transient db error")).when(dispatchService).processOrderReady(event);

        assertThrows(RuntimeException.class, () -> listener.handleOrderReady(event));
    }
}
