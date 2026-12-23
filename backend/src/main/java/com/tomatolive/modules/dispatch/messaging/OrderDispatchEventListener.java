package com.tomatolive.modules.dispatch.messaging;

import com.tomatolive.config.RabbitMqConfig;
import com.tomatolive.modules.dispatch.event.OrderReadyEvent;
import com.tomatolive.modules.dispatch.service.DispatchService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.amqp.rabbit.annotation.RabbitListener;
import org.springframework.stereotype.Component;

/**
 * Consumes order-ready events from RabbitMQ and triggers asynchronous rider dispatch.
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
        } catch (RuntimeException ex) {
            log.error("Failed to process order-ready dispatch event for orderId={}", event.orderId(), ex);
            throw ex;
        }
    }
}
