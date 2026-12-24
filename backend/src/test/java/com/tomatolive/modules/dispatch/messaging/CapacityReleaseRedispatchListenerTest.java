package com.tomatolive.modules.dispatch.messaging;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

import com.tomatolive.modules.dispatch.event.RiderCapacityReleasedEvent;
import com.tomatolive.modules.dispatch.service.DispatchService;
import com.tomatolive.modules.order.enums.OrderStatus;
import com.tomatolive.modules.tracking.event.OrderStatusChangedEvent;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.EnableTransactionManagement;
import org.springframework.transaction.support.AbstractPlatformTransactionManager;
import org.springframework.transaction.support.DefaultTransactionStatus;
import org.springframework.transaction.support.TransactionTemplate;

class CapacityReleaseRedispatchListenerTest {

    @Configuration
    @EnableTransactionManagement
    static class TestConfig {
        @Bean
        DispatchService dispatchService() {
            return mock(DispatchService.class);
        }

        @Bean
        PlatformTransactionManager transactionManager() {
            return new FakeTransactionManager();
        }

        @Bean
        CapacityReleaseRedispatchListener listener(DispatchService dispatchService) {
            return new CapacityReleaseRedispatchListener(dispatchService, 20);
        }
    }

    @Test
    void triggersRedispatchOnlyAfterCommitOnDeliveredStatus() {
        try (AnnotationConfigApplicationContext ctx = new AnnotationConfigApplicationContext(TestConfig.class)) {
            DispatchService dispatchService = ctx.getBean(DispatchService.class);
            PlatformTransactionManager txManager = ctx.getBean(PlatformTransactionManager.class);
            ApplicationEventPublisher publisher = ctx;
            TransactionTemplate tx = new TransactionTemplate(txManager);

            // Non-DELIVERED committed status -> ignored.
            tx.executeWithoutResult(status ->
                    publisher.publishEvent(new OrderStatusChangedEvent(UUID.randomUUID(), OrderStatus.READY, Instant.now()))
            );
            verify(dispatchService, never()).requeueUnassignedReadyOrders(20, Duration.ZERO);

            // DELIVERED rolled back -> must NOT trigger.
            tx.executeWithoutResult(status -> {
                publisher.publishEvent(new OrderStatusChangedEvent(UUID.randomUUID(), OrderStatus.DELIVERED, Instant.now()));
                status.setRollbackOnly();
            });
            verify(dispatchService, never()).requeueUnassignedReadyOrders(20, Duration.ZERO);

            // DELIVERED committed -> MUST trigger after commit.
            tx.executeWithoutResult(status -> {
                publisher.publishEvent(new OrderStatusChangedEvent(UUID.randomUUID(), OrderStatus.DELIVERED, Instant.now()));
                // Still inside transaction: listener must NOT have fired yet.
                verify(dispatchService, never()).requeueUnassignedReadyOrders(20, Duration.ZERO);
            });
            verify(dispatchService).requeueUnassignedReadyOrders(20, Duration.ZERO);
        }
    }

    @Test
    void brokerFailureDuringCapacityReleaseDoesNotBreakCommittedDelivery() {
        try (AnnotationConfigApplicationContext ctx = new AnnotationConfigApplicationContext(TestConfig.class)) {
            DispatchService dispatchService = ctx.getBean(DispatchService.class);
            PlatformTransactionManager txManager = ctx.getBean(PlatformTransactionManager.class);
            TransactionTemplate tx = new TransactionTemplate(txManager);

            doThrow(new IllegalStateException("RabbitMQ unavailable"))
                    .when(dispatchService).requeueUnassignedReadyOrders(20, Duration.ZERO);

            assertDoesNotThrow(() -> tx.executeWithoutResult(status ->
                    ctx.publishEvent(new OrderStatusChangedEvent(UUID.randomUUID(), OrderStatus.DELIVERED, Instant.now()))
            ));
            verify(dispatchService).requeueUnassignedReadyOrders(20, Duration.ZERO);
        }
    }

    @Test
    void triggersRedispatchOnlyAfterCommitOnRiderCapacityReleasedEvent() {
        try (AnnotationConfigApplicationContext ctx = new AnnotationConfigApplicationContext(TestConfig.class)) {
            DispatchService dispatchService = ctx.getBean(DispatchService.class);
            PlatformTransactionManager txManager = ctx.getBean(PlatformTransactionManager.class);
            TransactionTemplate tx = new TransactionTemplate(txManager);

            // Null riderId -> ignored even after commit.
            tx.executeWithoutResult(status ->
                    ctx.publishEvent(new RiderCapacityReleasedEvent(UUID.randomUUID(), null, Instant.now()))
            );
            verify(dispatchService, never()).requeueUnassignedReadyOrders(20, Duration.ZERO);

            // Rolled back -> must NOT trigger.
            tx.executeWithoutResult(status -> {
                ctx.publishEvent(new RiderCapacityReleasedEvent(UUID.randomUUID(), UUID.randomUUID(), Instant.now()));
                status.setRollbackOnly();
            });
            verify(dispatchService, never()).requeueUnassignedReadyOrders(20, Duration.ZERO);

            // Committed -> MUST trigger only after commit.
            tx.executeWithoutResult(status -> {
                ctx.publishEvent(new RiderCapacityReleasedEvent(UUID.randomUUID(), UUID.randomUUID(), Instant.now()));
                verify(dispatchService, never()).requeueUnassignedReadyOrders(20, Duration.ZERO);
            });
            verify(dispatchService).requeueUnassignedReadyOrders(20, Duration.ZERO);

            // Cancelled order status event by itself does NOT trigger duplicate redispatch.
            tx.executeWithoutResult(status ->
                    ctx.publishEvent(new OrderStatusChangedEvent(UUID.randomUUID(), OrderStatus.CANCELLED, Instant.now()))
            );
            verify(dispatchService).requeueUnassignedReadyOrders(20, Duration.ZERO);
        }
    }

    @Test
    void brokerFailureDuringCancellationCapacityReleaseDoesNotBreakCommittedCancel() {
        try (AnnotationConfigApplicationContext ctx = new AnnotationConfigApplicationContext(TestConfig.class)) {
            DispatchService dispatchService = ctx.getBean(DispatchService.class);
            PlatformTransactionManager txManager = ctx.getBean(PlatformTransactionManager.class);
            TransactionTemplate tx = new TransactionTemplate(txManager);

            doThrow(new IllegalStateException("RabbitMQ unavailable"))
                    .when(dispatchService).requeueUnassignedReadyOrders(20, Duration.ZERO);

            assertDoesNotThrow(() -> tx.executeWithoutResult(status ->
                    ctx.publishEvent(new RiderCapacityReleasedEvent(UUID.randomUUID(), UUID.randomUUID(), Instant.now()))
            ));
            verify(dispatchService).requeueUnassignedReadyOrders(20, Duration.ZERO);
        }
    }

    private static final class FakeTransactionManager extends AbstractPlatformTransactionManager {
        private static final ThreadLocal<Boolean> ACTIVE = new ThreadLocal<>();

        @Override
        protected Object doGetTransaction() {
            return new Object();
        }

        @Override
        protected boolean isExistingTransaction(Object transaction) {
            return Boolean.TRUE.equals(ACTIVE.get());
        }

        @Override
        protected void doBegin(Object transaction, TransactionDefinition definition) {
            ACTIVE.set(Boolean.TRUE);
        }

        @Override
        protected void doCommit(DefaultTransactionStatus status) {
            ACTIVE.remove();
        }

        @Override
        protected void doRollback(DefaultTransactionStatus status) {
            ACTIVE.remove();
        }
    }
}
