package com.tomatolive.modules.tracking.event;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.when;

import com.tomatolive.modules.auth.repository.AppUserRepository;
import com.tomatolive.modules.dispatch.config.DispatchProperties;
import com.tomatolive.modules.dispatch.entity.RiderDispatchProfile;
import com.tomatolive.modules.dispatch.entity.RiderOffer;
import com.tomatolive.modules.dispatch.enums.OfferStatus;
import com.tomatolive.modules.dispatch.exception.OrderAlreadyAssignedException;
import com.tomatolive.modules.dispatch.messaging.OrderDispatchEventPublisher;
import com.tomatolive.modules.dispatch.repository.RiderDispatchProfileRepository;
import com.tomatolive.modules.dispatch.repository.RiderOfferRepository;
import com.tomatolive.modules.dispatch.service.DispatchService;
import com.tomatolive.modules.dispatch.service.DispatchServiceImpl;
import com.tomatolive.modules.order.dto.UpdateOrderStatusRequest;
import com.tomatolive.modules.order.entity.Order;
import com.tomatolive.modules.order.enums.OrderStatus;
import com.tomatolive.modules.order.enums.PaymentStatus;
import com.tomatolive.modules.order.exception.OrderConflictException;
import com.tomatolive.modules.order.repository.OrderIdempotencyKeyRepository;
import com.tomatolive.modules.order.repository.OrderRepository;
import com.tomatolive.modules.order.service.OrderService;
import com.tomatolive.modules.order.service.OrderServiceImpl;
import com.tomatolive.modules.restaurant.repository.RestaurantLocationRepository;
import com.tomatolive.modules.rider.service.RiderLocationService;
import com.tomatolive.security.CustomUserDetails;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.orm.ObjectOptimisticLockingFailureException;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.TransactionException;
import org.springframework.transaction.annotation.EnableTransactionManagement;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;
import org.springframework.transaction.support.AbstractPlatformTransactionManager;
import org.springframework.transaction.support.DefaultTransactionStatus;
import org.springframework.transaction.support.TransactionTemplate;

class TrackingEventsAfterCommitTest {

    private static final Instant FIXED_INSTANT = Instant.parse("2026-12-23T18:30:00Z");

    private AnnotationConfigApplicationContext context;
    private RecordingTransactionManager transactionManager;
    private RecordingAfterCommitListener listener;
    private OrderRepository orderRepository;
    private RiderOfferRepository offerRepository;
    private RiderDispatchProfileRepository profileRepository;
    private OrderService orderService;
    private DispatchService dispatchService;

    @BeforeEach
    void setUp() {
        context = new AnnotationConfigApplicationContext(TestConfig.class);
        transactionManager = context.getBean(RecordingTransactionManager.class);
        listener = context.getBean(RecordingAfterCommitListener.class);
        orderRepository = context.getBean(OrderRepository.class);
        offerRepository = context.getBean(RiderOfferRepository.class);
        profileRepository = context.getBean(RiderDispatchProfileRepository.class);
        orderService = context.getBean(OrderService.class);
        dispatchService = context.getBean(DispatchService.class);

        reset(orderRepository, offerRepository, profileRepository);
        transactionManager.reset();
        listener.clear();
    }

    @AfterEach
    void tearDown() {
        context.close();
    }

    @Test
    void orderStatusEventIsDeliveredOnlyAfterCommit() {
        UUID orderId = UUID.randomUUID();
        UUID restaurantId = UUID.randomUUID();
        Order order = new Order(UUID.randomUUID(), restaurantId, OrderStatus.PLACED,
                new BigDecimal("250.00"), "221B Baker St", 28.6139, 77.2090);
        order.setId(orderId);
        order.setPaymentStatus(PaymentStatus.PAID);

        when(orderRepository.findById(orderId)).thenReturn(Optional.of(order));
        when(orderRepository.saveAndFlush(any(Order.class))).thenAnswer(invocation -> {
            assertTrue(listener.statusEvents.isEmpty(), "Event must not be delivered before commit");
            return invocation.getArgument(0);
        });

        orderService.updateOrderStatus(
                principal(restaurantId, "ROLE_RESTAURANT"),
                orderId,
                new UpdateOrderStatusRequest(OrderStatus.ACCEPTED)
        );

        assertEquals(1, transactionManager.commits);
        assertEquals(0, transactionManager.rollbacks);
        assertEquals(1, listener.statusEvents.size());
        assertEquals(1, listener.statusEventsCommittedFlags.size());
        assertTrue(listener.statusEventsCommittedFlags.get(0), "Listener must run only after doCommit completed");

        OrderStatusChangedEvent event = listener.statusEvents.get(0);
        assertEquals(orderId, event.orderId());
        assertEquals(OrderStatus.ACCEPTED, event.status());
        assertNotNull(event.updatedAt());
    }

    @Test
    void orderStatusEventIsNotDeliveredWhenSaveFailsAndTransactionRollsBack() {
        UUID orderId = UUID.randomUUID();
        UUID restaurantId = UUID.randomUUID();
        Order order = new Order(UUID.randomUUID(), restaurantId, OrderStatus.PLACED,
                new BigDecimal("250.00"), "221B Baker St", 28.6139, 77.2090);
        order.setId(orderId);
        order.setPaymentStatus(PaymentStatus.PAID);

        when(orderRepository.findById(orderId)).thenReturn(Optional.of(order));
        when(orderRepository.saveAndFlush(any(Order.class)))
                .thenThrow(new ObjectOptimisticLockingFailureException(Order.class, orderId));

        assertThrows(
                OrderConflictException.class,
                () -> orderService.updateOrderStatus(
                        principal(restaurantId, "ROLE_RESTAURANT"),
                        orderId,
                        new UpdateOrderStatusRequest(OrderStatus.ACCEPTED)
                )
        );

        assertEquals(0, transactionManager.commits);
        assertEquals(1, transactionManager.rollbacks);
        assertTrue(listener.statusEvents.isEmpty());
    }

    @Test
    void orderStatusEventIsNotDeliveredWhenCommitFails() {
        UUID orderId = UUID.randomUUID();
        UUID restaurantId = UUID.randomUUID();
        Order order = new Order(UUID.randomUUID(), restaurantId, OrderStatus.PLACED,
                new BigDecimal("250.00"), "221B Baker St", 28.6139, 77.2090);
        order.setId(orderId);
        order.setPaymentStatus(PaymentStatus.PAID);

        when(orderRepository.findById(orderId)).thenReturn(Optional.of(order));
        when(orderRepository.saveAndFlush(any(Order.class))).thenAnswer(invocation -> invocation.getArgument(0));
        transactionManager.failOnCommit = new ObjectOptimisticLockingFailureException(Order.class, orderId);

        assertThrows(
                OrderConflictException.class,
                () -> orderService.updateOrderStatus(
                        principal(restaurantId, "ROLE_RESTAURANT"),
                        orderId,
                        new UpdateOrderStatusRequest(OrderStatus.ACCEPTED)
                )
        );

        assertEquals(0, transactionManager.commits);
        assertEquals(1, transactionManager.rollbacks);
        assertTrue(listener.statusEvents.isEmpty());
    }

    @Test
    void orderStatusEventIsNotDeliveredWhenOuterTransactionRollsBack() {
        UUID orderId = UUID.randomUUID();
        UUID restaurantId = UUID.randomUUID();
        Order order = new Order(UUID.randomUUID(), restaurantId, OrderStatus.PLACED,
                new BigDecimal("250.00"), "221B Baker St", 28.6139, 77.2090);
        order.setId(orderId);
        order.setPaymentStatus(PaymentStatus.PAID);

        when(orderRepository.findById(orderId)).thenReturn(Optional.of(order));
        when(orderRepository.saveAndFlush(any(Order.class))).thenAnswer(invocation -> invocation.getArgument(0));

        TransactionTemplate outerTx = new TransactionTemplate(transactionManager);
        assertThrows(RuntimeException.class, () -> outerTx.execute(status -> {
            orderService.updateOrderStatus(
                    principal(restaurantId, "ROLE_RESTAURANT"),
                    orderId,
                    new UpdateOrderStatusRequest(OrderStatus.ACCEPTED)
            );
            assertTrue(listener.statusEvents.isEmpty(), "Event must wait for outermost transaction commit");
            throw new RuntimeException("Outer failure");
        }));

        assertEquals(0, transactionManager.commits);
        assertEquals(1, transactionManager.rollbacks);
        assertTrue(listener.statusEvents.isEmpty());
    }

    @Test
    void riderAssignedEventIsDeliveredOnlyAfterCommit() {
        UUID orderId = UUID.randomUUID();
        UUID riderId = UUID.randomUUID();
        UUID offerId = UUID.randomUUID();
        LocalDateTime now = LocalDateTime.ofInstant(FIXED_INSTANT, ZoneOffset.UTC);

        RiderOffer offer = new RiderOffer(orderId, riderId, OfferStatus.PENDING, 1.2, now.plusSeconds(30));
        offer.setId(offerId);

        Order order = new Order(UUID.randomUUID(), UUID.randomUUID(), OrderStatus.READY,
                new BigDecimal("300.00"), "10 Downing St", 28.6139, 77.2090);
        order.setId(orderId);

        when(offerRepository.findByIdForUpdate(offerId)).thenReturn(Optional.of(offer));
        when(orderRepository.findByIdForUpdate(orderId)).thenReturn(Optional.of(order));
        when(profileRepository.findById(riderId)).thenReturn(Optional.of(new RiderDispatchProfile(riderId, 1, 0)));
        when(profileRepository.tryIncrementActiveOrders(eq(riderId), any(LocalDateTime.class))).thenReturn(1);
        when(offerRepository.saveAndFlush(any(RiderOffer.class))).thenAnswer(invocation -> invocation.getArgument(0));
        when(orderRepository.saveAndFlush(any(Order.class))).thenAnswer(invocation -> {
            assertTrue(listener.riderAssignedEvents.isEmpty(), "Event must not be delivered before commit");
            return invocation.getArgument(0);
        });

        dispatchService.acceptOffer(principal(riderId, "ROLE_RIDER"), riderId, offerId);

        assertEquals(1, transactionManager.commits);
        assertEquals(0, transactionManager.rollbacks);
        assertEquals(1, listener.riderAssignedEvents.size());
        assertEquals(1, listener.riderAssignedCommittedFlags.size());
        assertTrue(listener.riderAssignedCommittedFlags.get(0), "Listener must run only after doCommit completed");

        OrderRiderAssignedEvent event = listener.riderAssignedEvents.get(0);
        assertEquals(orderId, event.orderId());
        assertEquals(riderId, event.riderId());
        assertEquals(FIXED_INSTANT, event.assignedAt());
    }

    @Test
    void riderAssignedEventIsNotDeliveredWhenCommitFails() {
        UUID orderId = UUID.randomUUID();
        UUID riderId = UUID.randomUUID();
        UUID offerId = UUID.randomUUID();
        LocalDateTime now = LocalDateTime.ofInstant(FIXED_INSTANT, ZoneOffset.UTC);

        RiderOffer offer = new RiderOffer(orderId, riderId, OfferStatus.PENDING, 1.2, now.plusSeconds(30));
        offer.setId(offerId);

        Order order = new Order(UUID.randomUUID(), UUID.randomUUID(), OrderStatus.READY,
                new BigDecimal("300.00"), "10 Downing St", 28.6139, 77.2090);
        order.setId(orderId);

        when(offerRepository.findByIdForUpdate(offerId)).thenReturn(Optional.of(offer));
        when(orderRepository.findByIdForUpdate(orderId)).thenReturn(Optional.of(order));
        when(profileRepository.findById(riderId)).thenReturn(Optional.of(new RiderDispatchProfile(riderId, 1, 0)));
        when(profileRepository.tryIncrementActiveOrders(eq(riderId), any(LocalDateTime.class))).thenReturn(1);
        when(offerRepository.saveAndFlush(any(RiderOffer.class))).thenAnswer(invocation -> invocation.getArgument(0));
        when(orderRepository.saveAndFlush(any(Order.class))).thenAnswer(invocation -> invocation.getArgument(0));
        transactionManager.failOnCommit = new ObjectOptimisticLockingFailureException(Order.class, orderId);

        assertThrows(
                OrderAlreadyAssignedException.class,
                () -> dispatchService.acceptOffer(principal(riderId, "ROLE_RIDER"), riderId, offerId)
        );

        assertEquals(0, transactionManager.commits);
        assertEquals(1, transactionManager.rollbacks);
        assertFalse(transactionManager.lastTxCommitted);
        assertTrue(listener.riderAssignedEvents.isEmpty());
    }

    private CustomUserDetails principal(UUID userId, String role) {
        return new CustomUserDetails(
                userId,
                role.toLowerCase() + "@example.com",
                "bcrypt-hash",
                List.of(new SimpleGrantedAuthority(role))
        );
    }

    @Configuration
    @EnableTransactionManagement
    static class TestConfig {

        @Bean
        RecordingTransactionManager transactionManager() {
            return new RecordingTransactionManager();
        }

        @Bean
        RecordingAfterCommitListener recordingAfterCommitListener(RecordingTransactionManager txManager) {
            return new RecordingAfterCommitListener(txManager);
        }

        @Bean
        OrderRepository orderRepository() {
            return mock(OrderRepository.class);
        }

        @Bean
        OrderIdempotencyKeyRepository orderIdempotencyKeyRepository() {
            return mock(OrderIdempotencyKeyRepository.class);
        }

        @Bean
        AppUserRepository appUserRepository() {
            return mock(AppUserRepository.class);
        }

        @Bean
        OrderDispatchEventPublisher orderDispatchEventPublisher() {
            return mock(OrderDispatchEventPublisher.class);
        }

        @Bean
        RiderDispatchProfileRepository riderDispatchProfileRepository() {
            return mock(RiderDispatchProfileRepository.class);
        }

        @Bean
        RestaurantLocationRepository restaurantLocationRepository() {
            return mock(RestaurantLocationRepository.class);
        }

        @Bean
        RiderOfferRepository riderOfferRepository() {
            return mock(RiderOfferRepository.class);
        }

        @Bean
        RiderLocationService riderLocationService() {
            return mock(RiderLocationService.class);
        }

        @Bean
        OrderServiceImpl orderServiceImpl(
                OrderRepository orderRepository,
                OrderIdempotencyKeyRepository idempotencyKeyRepository,
                AppUserRepository appUserRepository,
                OrderDispatchEventPublisher dispatchEventPublisher,
                org.springframework.context.ApplicationEventPublisher applicationEventPublisher,
                RiderDispatchProfileRepository profileRepository,
                RiderOfferRepository offerRepository,
                RestaurantLocationRepository restaurantLocationRepository,
                RecordingTransactionManager txManager
        ) {
            return new OrderServiceImpl(
                    orderRepository,
                    idempotencyKeyRepository,
                    appUserRepository,
                    dispatchEventPublisher,
                    applicationEventPublisher,
                    profileRepository,
                    offerRepository,
                    restaurantLocationRepository,
                    txManager
            );
        }

        @Bean
        DispatchServiceImpl dispatchServiceImpl(
                OrderRepository orderRepository,
                RiderOfferRepository offerRepository,
                RiderDispatchProfileRepository profileRepository,
                RestaurantLocationRepository restaurantLocationRepository,
                RiderLocationService riderLocationService,
                OrderDispatchEventPublisher dispatchEventPublisher,
                org.springframework.context.ApplicationEventPublisher applicationEventPublisher,
                RecordingTransactionManager txManager
        ) {
            return new DispatchServiceImpl(
                    orderRepository,
                    offerRepository,
                    profileRepository,
                    restaurantLocationRepository,
                    riderLocationService,
                    dispatchEventPublisher,
                    applicationEventPublisher,
                    new DispatchProperties(5.0, 20, 30, 1),
                    txManager,
                    Clock.fixed(FIXED_INSTANT, ZoneOffset.UTC)
            );
        }
    }

    static class RecordingAfterCommitListener {
        private final RecordingTransactionManager txManager;
        final List<OrderStatusChangedEvent> statusEvents = new ArrayList<>();
        final List<Boolean> statusEventsCommittedFlags = new ArrayList<>();
        final List<OrderRiderAssignedEvent> riderAssignedEvents = new ArrayList<>();
        final List<Boolean> riderAssignedCommittedFlags = new ArrayList<>();

        RecordingAfterCommitListener(RecordingTransactionManager txManager) {
            this.txManager = txManager;
        }

        @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
        public void onStatusChanged(OrderStatusChangedEvent event) {
            statusEvents.add(event);
            statusEventsCommittedFlags.add(txManager.lastTxCommitted);
        }

        @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
        public void onRiderAssigned(OrderRiderAssignedEvent event) {
            riderAssignedEvents.add(event);
            riderAssignedCommittedFlags.add(txManager.lastTxCommitted);
        }

        void clear() {
            statusEvents.clear();
            statusEventsCommittedFlags.clear();
            riderAssignedEvents.clear();
            riderAssignedCommittedFlags.clear();
        }
    }

    static class RecordingTransactionManager extends AbstractPlatformTransactionManager {
        private final ThreadLocal<FakeTxObject> currentTx = new ThreadLocal<>();
        int commits;
        int rollbacks;
        boolean lastTxCommitted;
        RuntimeException failOnCommit;

        RecordingTransactionManager() {
            setTransactionSynchronization(SYNCHRONIZATION_ALWAYS);
        }

        void reset() {
            currentTx.remove();
            commits = 0;
            rollbacks = 0;
            lastTxCommitted = false;
            failOnCommit = null;
        }

        @Override
        protected Object doGetTransaction() throws TransactionException {
            FakeTxObject existing = currentTx.get();
            return existing != null ? existing : new FakeTxObject();
        }

        @Override
        protected void doBegin(Object transaction, TransactionDefinition definition) throws TransactionException {
            lastTxCommitted = false;
            FakeTxObject tx = (FakeTxObject) transaction;
            tx.active = true;
            currentTx.set(tx);
        }

        @Override
        protected void doCommit(DefaultTransactionStatus status) throws TransactionException {
            if (failOnCommit != null) {
                RuntimeException ex = failOnCommit;
                failOnCommit = null;
                throw ex;
            }
            commits++;
            lastTxCommitted = true;
        }

        @Override
        protected void doRollback(DefaultTransactionStatus status) throws TransactionException {
            rollbacks++;
            lastTxCommitted = false;
        }

        @Override
        protected void doCleanupAfterCompletion(Object transaction) {
            ((FakeTxObject) transaction).active = false;
            currentTx.remove();
        }

        @Override
        protected boolean isExistingTransaction(Object transaction) throws TransactionException {
            return ((FakeTxObject) transaction).active;
        }

        private static final class FakeTxObject {
            boolean active;
        }
    }
}
