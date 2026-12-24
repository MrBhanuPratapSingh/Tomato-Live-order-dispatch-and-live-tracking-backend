package com.tomatolive.modules.order.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.tomatolive.modules.auth.repository.AppUserRepository;
import com.tomatolive.modules.dispatch.entity.RiderOffer;
import com.tomatolive.modules.dispatch.enums.OfferStatus;
import com.tomatolive.modules.dispatch.event.RiderCapacityReleasedEvent;
import com.tomatolive.modules.dispatch.messaging.OrderDispatchEventPublisher;
import com.tomatolive.modules.dispatch.repository.RiderDispatchProfileRepository;
import com.tomatolive.modules.dispatch.repository.RiderOfferRepository;
import com.tomatolive.modules.order.dto.CancelOrderRequest;
import com.tomatolive.modules.order.dto.CancelOrderResponse;
import com.tomatolive.modules.order.entity.Order;
import com.tomatolive.modules.order.enums.OrderStatus;
import com.tomatolive.modules.order.enums.PaymentStatus;
import com.tomatolive.modules.order.exception.InvalidOrderStatusTransitionException;
import com.tomatolive.modules.order.exception.OrderConflictException;
import com.tomatolive.modules.order.exception.OrderNotFoundException;
import com.tomatolive.modules.order.repository.OrderIdempotencyKeyRepository;
import com.tomatolive.modules.order.repository.OrderRepository;
import com.tomatolive.modules.payment.dto.PaymentWebhookResponse;
import com.tomatolive.modules.payment.entity.PaymentWebhookEvent;
import com.tomatolive.modules.payment.enums.WebhookProcessingStatus;
import com.tomatolive.modules.payment.repository.PaymentWebhookEventRepository;
import com.tomatolive.modules.payment.service.PaymentWebhookServiceImpl;
import com.tomatolive.modules.payment.service.PaymentWebhookSignatureVerifier;
import com.tomatolive.modules.restaurant.repository.RestaurantLocationRepository;
import com.tomatolive.modules.tracking.event.OrderStatusChangedEvent;
import com.tomatolive.security.CustomUserDetails;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.ReentrantLock;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.orm.ObjectOptimisticLockingFailureException;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.support.SimpleTransactionStatus;

@ExtendWith(MockitoExtension.class)
class OrderCancellationServiceTest {

    @Mock
    private OrderRepository orderRepository;

    @Mock
    private OrderIdempotencyKeyRepository idempotencyKeyRepository;

    @Mock
    private AppUserRepository appUserRepository;

    @Mock
    private OrderDispatchEventPublisher dispatchEventPublisher;

    @Mock
    private ApplicationEventPublisher applicationEventPublisher;

    @Mock
    private RiderDispatchProfileRepository riderDispatchProfileRepository;

    @Mock
    private RiderOfferRepository riderOfferRepository;

    @Mock
    private RestaurantLocationRepository restaurantLocationRepository;

    @Mock
    private PlatformTransactionManager transactionManager;

    private OrderServiceImpl orderService;

    @BeforeEach
    void setUp() {
        TransactionStatus txStatus = new SimpleTransactionStatus();
        org.mockito.Mockito.lenient().when(transactionManager.getTransaction(any(TransactionDefinition.class)))
                .thenReturn(txStatus);

        orderService = new OrderServiceImpl(
                orderRepository,
                idempotencyKeyRepository,
                appUserRepository,
                dispatchEventPublisher,
                applicationEventPublisher,
                riderDispatchProfileRepository,
                riderOfferRepository,
                restaurantLocationRepository,
                transactionManager
        );
    }

    private CustomUserDetails user(UUID id, String role) {
        return new CustomUserDetails(id, role.toLowerCase() + "@example.com", "hash",
                List.of(new SimpleGrantedAuthority(role)));
    }

    private Order createOrder(UUID orderId, UUID customerId, UUID restaurantId, OrderStatus status,
                              PaymentStatus paymentStatus, UUID assignedRiderId) {
        Order order = new Order(
                customerId,
                restaurantId,
                status,
                new BigDecimal("299.00"),
                "12 MG Road",
                28.6315,
                77.2167
        );
        order.setId(orderId);
        order.setPaymentStatus(paymentStatus);
        order.setAssignedRiderId(assignedRiderId);
        return order;
    }

    @Test
    void customerCanCancelOwnUnpaidPlacedOrder() {
        UUID orderId = UUID.randomUUID();
        UUID customerId = UUID.randomUUID();
        UUID restaurantId = UUID.randomUUID();
        Order order = createOrder(orderId, customerId, restaurantId, OrderStatus.PLACED, PaymentStatus.PENDING, null);

        when(riderOfferRepository.findByOrderIdAndStatusForUpdate(orderId, OfferStatus.PENDING))
                .thenReturn(List.of());
        when(orderRepository.findByIdForUpdate(orderId)).thenReturn(Optional.of(order));
        when(orderRepository.saveAndFlush(order)).thenReturn(order);

        CancelOrderResponse response = orderService.cancelOrder(
                user(customerId, "ROLE_CUSTOMER"), orderId, new CancelOrderRequest("Changed my mind"));

        assertEquals(orderId, response.orderId());
        assertEquals(OrderStatus.CANCELLED, response.status());
        assertEquals(PaymentStatus.PENDING, response.paymentStatus());
        assertNull(response.assignedRiderId());
        assertFalse(response.alreadyCancelled());
        assertEquals(0, response.expiredOfferCount());
        assertFalse(response.capacityReleased());
        assertFalse(response.refundRequired());
        assertNotNull(response.cancelledAt());

        InOrder lockOrder = inOrder(riderOfferRepository, orderRepository);
        lockOrder.verify(riderOfferRepository).findByOrderIdAndStatusForUpdate(orderId, OfferStatus.PENDING);
        lockOrder.verify(orderRepository).findByIdForUpdate(orderId);

        ArgumentCaptor<Object> eventCaptor = ArgumentCaptor.forClass(Object.class);
        verify(applicationEventPublisher, times(1)).publishEvent(eventCaptor.capture());
        assertTrue(eventCaptor.getValue() instanceof OrderStatusChangedEvent);
        OrderStatusChangedEvent statusEvent = (OrderStatusChangedEvent) eventCaptor.getValue();
        assertEquals(orderId, statusEvent.orderId());
        assertEquals(OrderStatus.CANCELLED, statusEvent.status());
        verifyNoInteractions(riderDispatchProfileRepository);
    }

    @Test
    void customerCancellingPaidPlacedOrderMarksRefundPendingWithoutClaimingCompletion() {
        UUID orderId = UUID.randomUUID();
        UUID customerId = UUID.randomUUID();
        UUID restaurantId = UUID.randomUUID();
        Order order = createOrder(orderId, customerId, restaurantId, OrderStatus.PLACED, PaymentStatus.PAID, null);

        when(riderOfferRepository.findByOrderIdAndStatusForUpdate(orderId, OfferStatus.PENDING))
                .thenReturn(List.of());
        when(orderRepository.findByIdForUpdate(orderId)).thenReturn(Optional.of(order));
        when(orderRepository.saveAndFlush(order)).thenReturn(order);

        CancelOrderResponse response = orderService.cancelOrder(
                user(customerId, "ROLE_CUSTOMER"), orderId, null);

        assertEquals(OrderStatus.CANCELLED, response.status());
        assertEquals(PaymentStatus.REFUND_PENDING, response.paymentStatus());
        assertTrue(response.refundRequired());
        assertTrue(response.message().toLowerCase().contains("not been completed"));
        assertEquals(PaymentStatus.REFUND_PENDING, order.getPaymentStatus());
    }

    @Test
    void customerDeniedOnOtherCustomersOrderAndNonPlacedStatuses() {
        UUID orderId = UUID.randomUUID();
        UUID ownerId = UUID.randomUUID();
        UUID otherCustomerId = UUID.randomUUID();
        UUID restaurantId = UUID.randomUUID();
        Order placedOrder = createOrder(orderId, ownerId, restaurantId, OrderStatus.PLACED, PaymentStatus.PENDING, null);

        when(riderOfferRepository.findByOrderIdAndStatusForUpdate(orderId, OfferStatus.PENDING))
                .thenReturn(List.of());
        when(orderRepository.findByIdForUpdate(orderId)).thenReturn(Optional.of(placedOrder));

        assertThrows(AccessDeniedException.class, () ->
                orderService.cancelOrder(user(otherCustomerId, "ROLE_CUSTOMER"), orderId, null));
        verify(orderRepository, never()).saveAndFlush(any());

        for (OrderStatus disallowed : List.of(
                OrderStatus.ACCEPTED, OrderStatus.READY, OrderStatus.PICKED_UP, OrderStatus.DELIVERED)) {
            Order order = createOrder(orderId, ownerId, restaurantId, disallowed, PaymentStatus.PAID, null);
            when(orderRepository.findByIdForUpdate(orderId)).thenReturn(Optional.of(order));
            assertThrows(InvalidOrderStatusTransitionException.class, () ->
                    orderService.cancelOrder(user(ownerId, "ROLE_CUSTOMER"), orderId, null));
        }
        verify(applicationEventPublisher, never()).publishEvent(any());
    }

    @Test
    void restaurantCanCancelUnassignedReadyOrderAndExpiresPendingOffers() {
        UUID orderId = UUID.randomUUID();
        UUID customerId = UUID.randomUUID();
        UUID restaurantId = UUID.randomUUID();
        Order order = createOrder(orderId, customerId, restaurantId, OrderStatus.READY, PaymentStatus.PAID, null);

        RiderOffer offer1 = new RiderOffer(orderId, UUID.randomUUID(), OfferStatus.PENDING, 1.2,
                LocalDateTime.now(ZoneOffset.UTC).plusSeconds(30));
        offer1.setId(UUID.randomUUID());
        RiderOffer offer2 = new RiderOffer(orderId, UUID.randomUUID(), OfferStatus.PENDING, 2.5,
                LocalDateTime.now(ZoneOffset.UTC).plusSeconds(30));
        offer2.setId(UUID.randomUUID());

        when(riderOfferRepository.findByOrderIdAndStatusForUpdate(orderId, OfferStatus.PENDING))
                .thenReturn(List.of(offer1, offer2));
        when(orderRepository.findByIdForUpdate(orderId)).thenReturn(Optional.of(order));
        when(orderRepository.saveAndFlush(order)).thenReturn(order);

        CancelOrderResponse response = orderService.cancelOrder(
                user(restaurantId, "ROLE_RESTAURANT"), orderId, new CancelOrderRequest("Item out of stock"));

        assertEquals(OrderStatus.CANCELLED, response.status());
        assertEquals(PaymentStatus.REFUND_PENDING, response.paymentStatus());
        assertEquals(2, response.expiredOfferCount());
        assertFalse(response.capacityReleased());
        assertTrue(response.refundRequired());

        assertEquals(OfferStatus.EXPIRED, offer1.getStatus());
        assertNotNull(offer1.getRespondedAt());
        assertEquals(OfferStatus.EXPIRED, offer2.getStatus());
        assertNotNull(offer2.getRespondedAt());
        verify(riderOfferRepository).saveAndFlush(offer1);
        verify(riderOfferRepository).saveAndFlush(offer2);
        verify(applicationEventPublisher, times(1)).publishEvent(any(OrderStatusChangedEvent.class));
        verify(applicationEventPublisher, never()).publishEvent(any(RiderCapacityReleasedEvent.class));
    }

    @Test
    void restaurantDeniedOnOtherRestaurantAssignedReadyPickedUpAndDelivered() {
        UUID orderId = UUID.randomUUID();
        UUID customerId = UUID.randomUUID();
        UUID restaurantId = UUID.randomUUID();
        UUID otherRestaurantId = UUID.randomUUID();
        UUID riderId = UUID.randomUUID();

        when(riderOfferRepository.findByOrderIdAndStatusForUpdate(orderId, OfferStatus.PENDING))
                .thenReturn(List.of());

        Order ownOrder = createOrder(orderId, customerId, restaurantId, OrderStatus.PLACED, PaymentStatus.PENDING, null);
        when(orderRepository.findByIdForUpdate(orderId)).thenReturn(Optional.of(ownOrder));
        assertThrows(AccessDeniedException.class, () ->
                orderService.cancelOrder(user(otherRestaurantId, "ROLE_RESTAURANT"), orderId, null));

        Order assignedReady = createOrder(orderId, customerId, restaurantId, OrderStatus.READY, PaymentStatus.PAID, riderId);
        when(orderRepository.findByIdForUpdate(orderId)).thenReturn(Optional.of(assignedReady));
        assertThrows(InvalidOrderStatusTransitionException.class, () ->
                orderService.cancelOrder(user(restaurantId, "ROLE_RESTAURANT"), orderId, null));

        Order pickedUp = createOrder(orderId, customerId, restaurantId, OrderStatus.PICKED_UP, PaymentStatus.PAID, riderId);
        when(orderRepository.findByIdForUpdate(orderId)).thenReturn(Optional.of(pickedUp));
        assertThrows(InvalidOrderStatusTransitionException.class, () ->
                orderService.cancelOrder(user(restaurantId, "ROLE_RESTAURANT"), orderId, null));

        Order delivered = createOrder(orderId, customerId, restaurantId, OrderStatus.DELIVERED, PaymentStatus.PAID, riderId);
        when(orderRepository.findByIdForUpdate(orderId)).thenReturn(Optional.of(delivered));
        assertThrows(InvalidOrderStatusTransitionException.class, () ->
                orderService.cancelOrder(user(restaurantId, "ROLE_RESTAURANT"), orderId, null));

        verifyNoInteractions(riderDispatchProfileRepository);
        verify(applicationEventPublisher, never()).publishEvent(any());
    }

    @Test
    void riderCannotCancelOrders() {
        assertThrows(AccessDeniedException.class, () ->
                orderService.cancelOrder(user(UUID.randomUUID(), "ROLE_RIDER"), UUID.randomUUID(), null));
        verifyNoInteractions(orderRepository, riderOfferRepository, applicationEventPublisher);
    }

    @Test
    void adminCanCancelAssignedPickedUpOrderAndReleasesCapacityOnce() {
        UUID orderId = UUID.randomUUID();
        UUID customerId = UUID.randomUUID();
        UUID restaurantId = UUID.randomUUID();
        UUID riderId = UUID.randomUUID();
        Order order = createOrder(orderId, customerId, restaurantId, OrderStatus.PICKED_UP, PaymentStatus.PAID, riderId);

        when(riderOfferRepository.findByOrderIdAndStatusForUpdate(orderId, OfferStatus.PENDING))
                .thenReturn(List.of());
        when(orderRepository.findByIdForUpdate(orderId)).thenReturn(Optional.of(order));
        when(riderDispatchProfileRepository.tryDecrementActiveOrders(eq(riderId), any(LocalDateTime.class)))
                .thenReturn(1);
        when(orderRepository.saveAndFlush(order)).thenReturn(order);

        CancelOrderResponse response = orderService.cancelOrder(
                user(UUID.randomUUID(), "ROLE_ADMIN"), orderId, new CancelOrderRequest("Ops intervention"));

        assertEquals(OrderStatus.CANCELLED, response.status());
        assertEquals(PaymentStatus.REFUND_PENDING, response.paymentStatus());
        assertEquals(riderId, response.assignedRiderId());
        assertTrue(response.capacityReleased());
        assertTrue(response.refundRequired());

        verify(riderDispatchProfileRepository, times(1))
                .tryDecrementActiveOrders(eq(riderId), any(LocalDateTime.class));

        ArgumentCaptor<Object> eventCaptor = ArgumentCaptor.forClass(Object.class);
        verify(applicationEventPublisher, times(2)).publishEvent(eventCaptor.capture());
        List<Object> events = eventCaptor.getAllValues();
        assertTrue(events.get(0) instanceof OrderStatusChangedEvent);
        assertEquals(OrderStatus.CANCELLED, ((OrderStatusChangedEvent) events.get(0)).status());
        assertTrue(events.get(1) instanceof RiderCapacityReleasedEvent);
        assertEquals(riderId, ((RiderCapacityReleasedEvent) events.get(1)).riderId());
        assertEquals(orderId, ((RiderCapacityReleasedEvent) events.get(1)).orderId());
    }

    @Test
    void adminCannotCancelDeliveredOrder() {
        UUID orderId = UUID.randomUUID();
        Order delivered = createOrder(orderId, UUID.randomUUID(), UUID.randomUUID(),
                OrderStatus.DELIVERED, PaymentStatus.PAID, UUID.randomUUID());

        when(riderOfferRepository.findByOrderIdAndStatusForUpdate(orderId, OfferStatus.PENDING))
                .thenReturn(List.of());
        when(orderRepository.findByIdForUpdate(orderId)).thenReturn(Optional.of(delivered));

        assertThrows(InvalidOrderStatusTransitionException.class, () ->
                orderService.cancelOrder(user(UUID.randomUUID(), "ROLE_ADMIN"), orderId, null));
        verifyNoInteractions(riderDispatchProfileRepository);
        verify(applicationEventPublisher, never()).publishEvent(any());
    }

    @Test
    void repeatedCancellationIsIdempotentWithoutDuplicateEventsOrCapacityRelease() {
        UUID orderId = UUID.randomUUID();
        UUID customerId = UUID.randomUUID();
        UUID restaurantId = UUID.randomUUID();
        UUID riderId = UUID.randomUUID();
        Order cancelled = createOrder(orderId, customerId, restaurantId,
                OrderStatus.CANCELLED, PaymentStatus.REFUND_PENDING, riderId);

        when(riderOfferRepository.findByOrderIdAndStatusForUpdate(orderId, OfferStatus.PENDING))
                .thenReturn(List.of());
        when(orderRepository.findByIdForUpdate(orderId)).thenReturn(Optional.of(cancelled));

        CancelOrderResponse response = orderService.cancelOrder(
                user(customerId, "ROLE_CUSTOMER"), orderId, null);

        assertEquals(OrderStatus.CANCELLED, response.status());
        assertEquals(PaymentStatus.REFUND_PENDING, response.paymentStatus());
        assertTrue(response.alreadyCancelled());
        assertEquals(0, response.expiredOfferCount());
        assertFalse(response.capacityReleased());
        assertTrue(response.refundRequired());
        verify(orderRepository, never()).saveAndFlush(any());
        verifyNoInteractions(riderDispatchProfileRepository);
        verify(applicationEventPublisher, never()).publishEvent(any());
    }

    @Test
    void missingOrderAndOptimisticLockConflictAreHandledCleanly() {
        UUID orderId = UUID.randomUUID();
        when(riderOfferRepository.findByOrderIdAndStatusForUpdate(orderId, OfferStatus.PENDING))
                .thenReturn(List.of());
        when(orderRepository.findByIdForUpdate(orderId)).thenReturn(Optional.empty());

        assertThrows(OrderNotFoundException.class, () ->
                orderService.cancelOrder(user(UUID.randomUUID(), "ROLE_ADMIN"), orderId, null));

        Order order = createOrder(orderId, UUID.randomUUID(), UUID.randomUUID(),
                OrderStatus.PLACED, PaymentStatus.PENDING, null);
        when(orderRepository.findByIdForUpdate(orderId)).thenReturn(Optional.of(order));
        when(orderRepository.saveAndFlush(order))
                .thenThrow(new ObjectOptimisticLockingFailureException(Order.class, orderId));

        assertThrows(OrderConflictException.class, () ->
                orderService.cancelOrder(user(UUID.randomUUID(), "ROLE_ADMIN"), orderId, null));
    }

    @Test
    void concurrentDuplicateCancellationsReleaseCapacityAndEmitEventsExactlyOnce() throws Exception {
        UUID orderId = UUID.randomUUID();
        UUID customerId = UUID.randomUUID();
        UUID restaurantId = UUID.randomUUID();
        UUID riderId = UUID.randomUUID();
        UUID adminId = UUID.randomUUID();

        Order sharedOrder = createOrder(orderId, customerId, restaurantId,
                OrderStatus.PICKED_UP, PaymentStatus.PAID, riderId);

        ReentrantLock dbRowLock = new ReentrantLock();
        PlatformTransactionManager lockingTxManager = new PlatformTransactionManager() {
            @Override
            public TransactionStatus getTransaction(TransactionDefinition definition) {
                dbRowLock.lock();
                return new SimpleTransactionStatus();
            }

            @Override
            public void commit(TransactionStatus status) {
                dbRowLock.unlock();
            }

            @Override
            public void rollback(TransactionStatus status) {
                dbRowLock.unlock();
            }
        };

        OrderServiceImpl concurrentService = new OrderServiceImpl(
                orderRepository,
                idempotencyKeyRepository,
                appUserRepository,
                dispatchEventPublisher,
                applicationEventPublisher,
                riderDispatchProfileRepository,
                riderOfferRepository,
                restaurantLocationRepository,
                lockingTxManager
        );

        when(riderOfferRepository.findByOrderIdAndStatusForUpdate(orderId, OfferStatus.PENDING))
                .thenReturn(List.of());
        when(orderRepository.findByIdForUpdate(orderId)).thenReturn(Optional.of(sharedOrder));
        when(riderDispatchProfileRepository.tryDecrementActiveOrders(eq(riderId), any(LocalDateTime.class)))
                .thenReturn(1);
        when(orderRepository.saveAndFlush(sharedOrder)).thenReturn(sharedOrder);

        CountDownLatch ready = new CountDownLatch(2);
        CountDownLatch start = new CountDownLatch(1);
        ExecutorService executor = Executors.newFixedThreadPool(2);
        try {
            Future<CancelOrderResponse> f1 = executor.submit(() -> {
                ready.countDown();
                start.await();
                return concurrentService.cancelOrder(user(adminId, "ROLE_ADMIN"), orderId, null);
            });
            Future<CancelOrderResponse> f2 = executor.submit(() -> {
                ready.countDown();
                start.await();
                return concurrentService.cancelOrder(user(adminId, "ROLE_ADMIN"), orderId, null);
            });

            assertTrue(ready.await(5, TimeUnit.SECONDS));
            start.countDown();

            CancelOrderResponse r1 = f1.get(5, TimeUnit.SECONDS);
            CancelOrderResponse r2 = f2.get(5, TimeUnit.SECONDS);

            List<CancelOrderResponse> responses = List.of(r1, r2);
            assertEquals(1, responses.stream().filter(r -> !r.alreadyCancelled()).count());
            assertEquals(1, responses.stream().filter(CancelOrderResponse::alreadyCancelled).count());
            assertEquals(1, responses.stream().filter(CancelOrderResponse::capacityReleased).count());

            verify(riderDispatchProfileRepository, times(1))
                    .tryDecrementActiveOrders(eq(riderId), any(LocalDateTime.class));
            verify(applicationEventPublisher, times(1)).publishEvent(any(OrderStatusChangedEvent.class));
            verify(applicationEventPublisher, times(1)).publishEvent(any(RiderCapacityReleasedEvent.class));
        } finally {
            executor.shutdownNow();
        }
    }

    @Test
    void latePaymentWebhookCannotResurrectCancelledOrder() {
        UUID orderId = UUID.randomUUID();
        Order cancelled = createOrder(orderId, UUID.randomUUID(), UUID.randomUUID(),
                OrderStatus.CANCELLED, PaymentStatus.PENDING, null);

        PaymentWebhookSignatureVerifier verifier = org.mockito.Mockito.mock(PaymentWebhookSignatureVerifier.class);
        PaymentWebhookEventRepository webhookRepo = org.mockito.Mockito.mock(PaymentWebhookEventRepository.class);
        ApplicationEventPublisher webhookEventPublisher = org.mockito.Mockito.mock(ApplicationEventPublisher.class);
        Clock fixedClock = Clock.fixed(Instant.parse("2026-12-24T12:00:00Z"), ZoneOffset.UTC);

        PaymentWebhookServiceImpl webhookService = new PaymentWebhookServiceImpl(
                verifier,
                webhookRepo,
                orderRepository,
                webhookEventPublisher,
                new ObjectMapper(),
                transactionManager,
                fixedClock
        );

        when(webhookRepo.findByEventId("evt_late_1")).thenReturn(Optional.empty());
        when(orderRepository.findByIdForUpdate(orderId)).thenReturn(Optional.of(cancelled));
        when(webhookRepo.saveAndFlush(any(PaymentWebhookEvent.class)))
                .thenAnswer(invocation -> invocation.getArgument(0));

        byte[] rawBody = ("{\"id\":\"evt_late_1\",\"type\":\"payment.succeeded\",\"data\":{\"order_id\":\""
                + orderId + "\",\"amount\":299.00}}").getBytes(StandardCharsets.UTF_8);

        PaymentWebhookResponse response = webhookService.processWebhook("t=1700000000,v1=valid", rawBody);

        assertEquals(WebhookProcessingStatus.IGNORED.name(), response.status());
        assertEquals(OrderStatus.CANCELLED, cancelled.getStatus());
        assertEquals(PaymentStatus.PENDING, cancelled.getPaymentStatus());
        verify(webhookEventPublisher, never()).publishEvent(any());
        verify(orderRepository, never()).saveAndFlush(cancelled);
    }
}
