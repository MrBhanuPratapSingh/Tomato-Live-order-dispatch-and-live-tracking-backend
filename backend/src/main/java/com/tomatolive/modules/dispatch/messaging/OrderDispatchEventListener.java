package com.tomatolive.modules.dispatch.messaging;

import com.tomatolive.config.RabbitMqConfig;
import com.tomatolive.modules.dispatch.event.OrderReadyEvent;
import com.tomatolive.modules.dispatch.exception.MissingRestaurantLocationException;
import com.tomatolive.modules.dispatch.service.DispatchService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.amqp.AmqpRejectAndDontRequeueException;
import org.springframework.amqp.rabbit.annotation.RabbitListener;
import org.springframework.stereotype.Component;

/**
 * Consumes order-ready events from RabbitMQ and triggers asynchronous rider dispatch.
 * Transient errors are retried with bounded backoff by the listener container and then
 * routed to {@code tomato.dispatch.order-ready.dlq} (never requeued indefinitely).
 */
@Component
public class OrderDispatchEventListener {

    private static final Logger log = LoggerFactory.getLogger(OrderDispatchEventListener.class);

    private final DispatchService dispatchService;

    public OrderDispatchEventListener(DispatchService dispatchService) {
        this.dispatchService = dispatchService;
    }

    @RabbitListener(queues = RabbitMqConfig.ORDER_READY_QUEUE)
    public void handleOrderReady(OrderReadyEvent event) {
        if (event == null || event.orderId() == null) {
            log.warn("Ignoring malformed order-ready dispatch event with null payload or orderId");
            return;
        }
        try {
            dispatchService.processOrderReady(event);
        } catch (MissingRestaurantLocationException | IllegalArgumentException ex) {
            // Permanent failure until restaurant coordinates or payload are fixed; reject to DLQ without infinite requeue.
            log.error("Permanent dispatch failure for orderId={}; routing to DLQ: {}",
                    event.orderId(), ex.getMessage());
            throw new AmqpRejectAndDontRequeueException(ex.getMessage(), ex);
        } catch (RuntimeException ex) {
            log.error("Transient dispatch failure for orderId={}; will retry up to configured limit before DLQ",
                    event.orderId(), ex);
            throw ex;
        }
    }
}
