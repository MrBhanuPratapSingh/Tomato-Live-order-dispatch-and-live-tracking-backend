package com.tomatolive.config;

import org.springframework.amqp.core.Binding;
import org.springframework.amqp.core.BindingBuilder;
import org.springframework.amqp.core.DirectExchange;
import org.springframework.amqp.core.Queue;
import org.springframework.amqp.core.QueueBuilder;
import org.springframework.amqp.rabbit.connection.ConnectionFactory;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.amqp.support.converter.Jackson2JsonMessageConverter;
import org.springframework.amqp.support.converter.MessageConverter;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * RabbitMQ configuration including durable dispatch exchange, queue, and dead-letter queue.
 */
@Configuration
public class RabbitMqConfig {

    public static final String DISPATCH_EXCHANGE = "tomato.dispatch.exchange";
    public static final String ORDER_READY_QUEUE = "tomato.dispatch.order-ready.queue";
    public static final String ORDER_READY_ROUTING_KEY = "order.ready";

    public static final String DISPATCH_DLX = "tomato.dispatch.dlx";
    public static final String ORDER_READY_DLQ = "tomato.dispatch.order-ready.dlq";
    public static final String ORDER_READY_DLQ_ROUTING_KEY = "order.ready.dlq";

    @Bean
    public DirectExchange dispatchExchange() {
        return new DirectExchange(DISPATCH_EXCHANGE, true, false);
    }

    @Bean
    public DirectExchange dispatchDeadLetterExchange() {
        return new DirectExchange(DISPATCH_DLX, true, false);
    }

    @Bean
    public Queue orderReadyQueue() {
        return QueueBuilder.durable(ORDER_READY_QUEUE)
                .withArgument("x-dead-letter-exchange", DISPATCH_DLX)
                .withArgument("x-dead-letter-routing-key", ORDER_READY_DLQ_ROUTING_KEY)
                .build();
    }

    @Bean
    public Queue orderReadyDeadLetterQueue() {
        return QueueBuilder.durable(ORDER_READY_DLQ).build();
    }

    @Bean
    public Binding orderReadyBinding(Queue orderReadyQueue, DirectExchange dispatchExchange) {
        return BindingBuilder.bind(orderReadyQueue)
                .to(dispatchExchange)
                .with(ORDER_READY_ROUTING_KEY);
    }

    @Bean
    public Binding orderReadyDeadLetterBinding(
            Queue orderReadyDeadLetterQueue,
            DirectExchange dispatchDeadLetterExchange
    ) {
        return BindingBuilder.bind(orderReadyDeadLetterQueue)
                .to(dispatchDeadLetterExchange)
                .with(ORDER_READY_DLQ_ROUTING_KEY);
    }

    @Bean
    public MessageConverter jsonMessageConverter() {
        return new Jackson2JsonMessageConverter();
    }

    @Bean
    public RabbitTemplate rabbitTemplate(ConnectionFactory connectionFactory, MessageConverter jsonMessageConverter) {
        RabbitTemplate rabbitTemplate = new RabbitTemplate(connectionFactory);
        rabbitTemplate.setMessageConverter(jsonMessageConverter);
        return rabbitTemplate;
    }
}
