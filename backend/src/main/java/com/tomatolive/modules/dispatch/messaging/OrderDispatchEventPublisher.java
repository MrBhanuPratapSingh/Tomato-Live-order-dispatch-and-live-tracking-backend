package com.tomatolive.modules.dispatch.messaging;

import com.tomatolive.config.RabbitMqConfig;
import com.tomatolive.modules.dispatch.event.OrderReadyEvent;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.stereotype.Component;

/**
 * Publishes order-ready dispatch events to RabbitMQ.
 */
@Component
public class OrderDispatchEventPublisher {

    private static final Logger log = LoggerFactory.getLogger(OrderDispatchEventPublisher.class);

    private final RabbitTemplate rabbitTemplate;

    public OrderDispatchEventPublisher(RabbitTemplate rabbitTemplate) {
        this.rabbitTemplate = rabbitTemplate;
    }

    public void publishOrderReady(OrderReadyEvent event) {
        log.info("Publishing order-ready dispatch event for orderId={}", event.orderId());
        rabbitTemplate.convertAndSend(
                RabbitMqConfig.DISPATCH_EXCHANGE,
                RabbitMqConfig.ORDER_READY_ROUTING_KEY,
                event
        );
    }
}
