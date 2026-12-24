package com.tomatolive.modules.order.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.tomatolive.modules.auth.entity.AppUser;
import com.tomatolive.modules.auth.entity.UserRole;
import com.tomatolive.modules.auth.repository.AppUserRepository;
import com.tomatolive.modules.dispatch.event.OrderReadyEvent;
import com.tomatolive.modules.dispatch.exception.MissingRestaurantLocationException;
import com.tomatolive.modules.dispatch.exception.OrderAlreadyAssignedException;
import com.tomatolive.modules.dispatch.messaging.OrderDispatchEventPublisher;
import com.tomatolive.modules.dispatch.repository.RiderDispatchProfileRepository;
import com.tomatolive.modules.dispatch.repository.RiderOfferRepository;
import com.tomatolive.modules.order.dto.CreateOrderRequest;
import com.tomatolive.modules.order.dto.OrderResponse;
import com.tomatolive.modules.order.dto.RedispatchResponse;
import com.tomatolive.modules.order.dto.UpdateOrderStatusRequest;
import com.tomatolive.modules.order.entity.Order;
import com.tomatolive.modules.order.entity.OrderIdempotencyKey;
import com.tomatolive.modules.order.enums.OrderStatus;
import com.tomatolive.modules.order.enums.PaymentStatus;
import com.tomatolive.modules.order.exception.IdempotencyConflictException;
import com.tomatolive.modules.order.exception.InvalidIdempotencyKeyException;
import com.tomatolive.modules.order.exception.InvalidOrderStatusTransitionException;
import com.tomatolive.modules.order.exception.InvalidRestaurantException;
import com.tomatolive.modules.order.exception.OrderConflictException;
import com.tomatolive.modules.order.exception.OrderNotFoundException;
import com.tomatolive.modules.order.exception.RestaurantNotFoundException;
import com.tomatolive.modules.order.repository.OrderIdempotencyKeyRepository;
import com.tomatolive.modules.order.repository.OrderRepository;
import com.tomatolive.modules.restaurant.entity.RestaurantLocation;
import com.tomatolive.modules.restaurant.repository.RestaurantLocationRepository;
import com.tomatolive.modules.tracking.event.OrderStatusChangedEvent;
import com.tomatolive.security.CustomUserDetails;
import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.orm.ObjectOptimisticLockingFailureException;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.support.SimpleTransactionStatus;

@ExtendWith(MockitoExtension.class)
class OrderServiceImplTest {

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

    private OrderServiceImpl orderService;
    private UUID customerId;
    private UUID restaurantId;
    private CustomUserDetails customerPrincipal;
    private AppUser restaurantUser;

    @BeforeEach
    void setUp() {
        PlatformTransactionManager txManager = new NoOpTransactionManager();
        orderService = new OrderServiceImpl(
                orderRepository,
                idempotencyKeyRepository,
                appUserRepository,
                dispatchEventPublisher,
                applicationEventPublisher,
                riderDispatchProfileRepository,
                riderOfferRepository,
                restaurantLocationRepository,
                txManager
        );

        customerId = UUID.randomUUID();
        restaurantId = UUID.randomUUID();
        customerPrincipal = new CustomUserDetails(
                customerId,
                "customer@example.com",
                "bcrypt-hash",
                List.of(new SimpleGrantedAuthority("ROLE_CUSTOMER"))
        );

        restaurantUser = new AppUser("Tomato Kitchen", "kitchen@example.com", "bcrypt-hash", UserRole.RESTAURANT);
        restaurantUser.setId(restaurantId);
    }

    private CreateOrderRequest sampleRequest(BigDecimal amount) {
        return new CreateOrderRequest(restaurantId, amount, "123 Main St", 12.9716, 77.5946);
    }

    private Order savedOrder(UUID orderId, UUID custId, CreateOrderRequest request) {
        Order order = new Order(
                custId,
                request.getRestaurantId(),
                OrderStatus.PLACED,
                request.getTotalAmount(),
                request.getDeliveryAddress().trim(),
                request.getDeliveryLatitude(),
                request.getDeliveryLongitude()
        );
        order.setId(orderId);
        order.setCreatedAt(LocalDateTime.now());
        order.setUpdatedAt(LocalDateTime.now());
        return order;
    }

    @Test
    void createOrderSavesPlacedOrderForAuthenticatedCustomerAndStoresIdempotencyKey() {
        CreateOrderRequest request = sampleRequest(new BigDecimal("350.00"));
        UUID orderId = UUID.randomUUID();

        when(idempotencyKeyRepository.findByCustomerIdAndIdempotencyKey(customerId, "key-1"))
                .thenReturn(Optional.empty());
        when(appUserRepository.findById(restaurantId)).thenReturn(Optional.of(restaurantUser));
        when(orderRepository.saveAndFlush(any(Order.class))).thenAnswer(invocation -> {
            Order order = invocation.getArgument(0);
            order.setId(orderId);
            order.setCreatedAt(LocalDateTime.now());
            return order;
        });
        when(idempotencyKeyRepository.saveAndFlush(any(OrderIdempotencyKey.class)))
                .thenAnswer(invocation -> invocation.getArgument(0));

        OrderResponse response = orderService.createOrder(customerPrincipal, request, "key-1");

        assertNotNull(response);
        assertEquals(orderId, response.getOrderId());
        assertEquals(customerId, response.getCustomerId());
        assertEquals(restaurantId, response.getRestaurantId());
        assertEquals(OrderStatus.PLACED, response.getStatus());
        assertEquals(new BigDecimal("350.00"), response.getTotalAmount());
        assertEquals("123 Main St", response.getDeliveryAddress());
        assertEquals(12.9716, response.getDeliveryLatitude());
        assertEquals(77.5946, response.getDeliveryLongitude());
        assertNotNull(response.getCreatedAt());

        ArgumentCaptor<OrderIdempotencyKey> keyCaptor = ArgumentCaptor.forClass(OrderIdempotencyKey.class);
        verify(idempotencyKeyRepository).saveAndFlush(keyCaptor.capture());
        assertEquals(customerId, keyCaptor.getValue().getCustomerId());
        assertEquals("key-1", keyCaptor.getValue().getIdempotencyKey());
        assertEquals(orderId, keyCaptor.getValue().getOrderId());
        assertEquals(64, keyCaptor.getValue().getRequestHash().length());
    }

    @Test
    void createOrderThrowsWhenRestaurantNotFound() {
        CreateOrderRequest request = sampleRequest(new BigDecimal("199.00"));
        when(idempotencyKeyRepository.findByCustomerIdAndIdempotencyKey(customerId, "key-missing"))
                .thenReturn(Optional.empty());
        when(appUserRepository.findById(restaurantId)).thenReturn(Optional.empty());

        assertThrows(
                RestaurantNotFoundException.class,
                () -> orderService.createOrder(customerPrincipal, request, "key-missing")
        );
        verify(orderRepository, never()).saveAndFlush(any(Order.class));
    }

    @Test
    void createOrderThrowsWhenTargetUserIsNotRestaurantRole() {
        AppUser riderUser = new AppUser("Rider One", "rider@example.com", "bcrypt-hash", UserRole.RIDER);
        riderUser.setId(restaurantId);

        CreateOrderRequest request = sampleRequest(new BigDecimal("199.00"));
        when(idempotencyKeyRepository.findByCustomerIdAndIdempotencyKey(customerId, "key-role"))
                .thenReturn(Optional.empty());
        when(appUserRepository.findById(restaurantId)).thenReturn(Optional.of(riderUser));

        assertThrows(
                InvalidRestaurantException.class,
                () -> orderService.createOrder(customerPrincipal, request, "key-role")
        );
        verify(orderRepository, never()).saveAndFlush(any(Order.class));
    }

    @Test
    void createOrderRejectsNonCustomerPrincipal() {
        CustomUserDetails riderPrincipal = new CustomUserDetails(
                UUID.randomUUID(),
                "rider@example.com",
                "bcrypt-hash",
                List.of(new SimpleGrantedAuthority("ROLE_RIDER"))
        );

        assertThrows(
                AccessDeniedException.class,
                () -> orderService.createOrder(riderPrincipal, sampleRequest(new BigDecimal("100.00")), "key-rider")
        );
        verify(orderRepository, never()).saveAndFlush(any(Order.class));
    }

    @Test
    void createOrderRejectsBlankIdempotencyKey() {
        assertThrows(
                InvalidIdempotencyKeyException.class,
                () -> orderService.createOrder(customerPrincipal, sampleRequest(new BigDecimal("100.00")), "   ")
        );
    }

    @Test
    void repeatedIdempotencyKeyWithSamePayloadReturnsOriginalOrder() {
        CreateOrderRequest request = sampleRequest(new BigDecimal("350.00"));
        Map<String, OrderIdempotencyKey> keyStore = new ConcurrentHashMap<>();
        Map<UUID, Order> orderStore = new ConcurrentHashMap<>();

        stubInMemoryPersistence(keyStore, orderStore, new AtomicInteger(), true);

        OrderResponse first = orderService.createOrder(customerPrincipal, request, "retry-key");
        OrderResponse second = orderService.createOrder(customerPrincipal, request, "retry-key");

        assertEquals(first.getOrderId(), second.getOrderId());
        assertEquals(1, orderStore.size());
    }

    @Test
    void sameIdempotencyKeyWithDifferentPayloadThrowsConflict() {
        Map<String, OrderIdempotencyKey> keyStore = new ConcurrentHashMap<>();
        Map<UUID, Order> orderStore = new ConcurrentHashMap<>();

        stubInMemoryPersistence(keyStore, orderStore, new AtomicInteger(), false);

        orderService.createOrder(customerPrincipal, sampleRequest(new BigDecimal("350.00")), "conflict-key");

        assertThrows(
                IdempotencyConflictException.class,
                () -> orderService.createOrder(
                        customerPrincipal,
                        sampleRequest(new BigDecimal("499.00")),
                        "conflict-key"
                )
        );
        assertEquals(1, orderStore.size());
    }

    @Test
    void differentCustomersCanUseSameIdempotencyKeyIndependently() {
        Map<String, OrderIdempotencyKey> keyStore = new ConcurrentHashMap<>();
        Map<UUID, Order> orderStore = new ConcurrentHashMap<>();
        stubInMemoryPersistence(keyStore, orderStore, new AtomicInteger(), false);

        CustomUserDetails otherCustomer = new CustomUserDetails(
                UUID.randomUUID(),
                "other@example.com",
                "bcrypt-hash",
                List.of(new SimpleGrantedAuthority("ROLE_CUSTOMER"))
        );

        OrderResponse first = orderService.createOrder(customerPrincipal, sampleRequest(new BigDecimal("250.00")), "shared-key");
        OrderResponse second = orderService.createOrder(otherCustomer, sampleRequest(new BigDecimal("250.00")), "shared-key");

        assertNotEquals(first.getOrderId(), second.getOrderId());
        assertEquals(2, orderStore.size());
    }

    @Test
    void concurrentDuplicateRequestsReturnSameOrderWithoutCreatingDuplicate() throws Exception {
        CreateOrderRequest request = sampleRequest(new BigDecimal("350.00"));
        UUID winningOrderId = UUID.randomUUID();
        Order winningOrder = savedOrder(winningOrderId, customerId, request);

        Map<String, OrderIdempotencyKey> committedKeys = new ConcurrentHashMap<>();
        Map<UUID, Order> committedOrders = new ConcurrentHashMap<>();
        AtomicInteger keyInsertAttempts = new AtomicInteger();

        // Simulate both concurrent threads missing the initial pre-check and racing to insert the unique key.
        when(appUserRepository.findById(restaurantId)).thenReturn(Optional.of(restaurantUser));
        when(orderRepository.saveAndFlush(any(Order.class))).thenAnswer(invocation -> {
            Order order = invocation.getArgument(0);
            order.setId(winningOrderId);
            order.setCreatedAt(LocalDateTime.now());
            return order;
        });
        when(idempotencyKeyRepository.findByCustomerIdAndIdempotencyKey(customerId, "race-key"))
                .thenAnswer(invocation -> Optional.ofNullable(committedKeys.get(customerId + ":race-key")));
        when(idempotencyKeyRepository.saveAndFlush(any(OrderIdempotencyKey.class))).thenAnswer(invocation -> {
            OrderIdempotencyKey candidate = invocation.getArgument(0);
            String compositeKey = candidate.getCustomerId() + ":" + candidate.getIdempotencyKey();
            if (keyInsertAttempts.incrementAndGet() == 1) {
                committedOrders.put(winningOrderId, winningOrder);
                committedKeys.put(compositeKey, candidate);
                return candidate;
            }
            // Simulate PostgreSQL unique constraint uk_order_idempotency_customer_key violation on losing thread.
            throw new DataIntegrityViolationException("duplicate key value violates unique constraint \"uk_order_idempotency_customer_key\"");
        });
        when(orderRepository.findById(winningOrderId)).thenAnswer(invocation -> Optional.ofNullable(committedOrders.get(winningOrderId)));

        CountDownLatch ready = new CountDownLatch(2);
        CountDownLatch start = new CountDownLatch(1);
        ExecutorService executor = Executors.newFixedThreadPool(2);
        try {
            Future<OrderResponse> f1 = executor.submit(() -> {
                ready.countDown();
                start.await();
                return orderService.createOrder(customerPrincipal, request, "race-key");
            });
            Future<OrderResponse> f2 = executor.submit(() -> {
                ready.countDown();
                start.await();
                return orderService.createOrder(customerPrincipal, request, "race-key");
            });

            ready.await();
            start.countDown();

            OrderResponse r1 = f1.get();
            OrderResponse r2 = f2.get();

            assertEquals(winningOrderId, r1.getOrderId());
            assertEquals(winningOrderId, r2.getOrderId());
            assertEquals(1, committedOrders.size());
            assertEquals(1, committedKeys.size());
        } finally {
            executor.shutdownNow();
        }
    }

    private void stubInMemoryPersistence(
            Map<String, OrderIdempotencyKey> keyStore,
            Map<UUID, Order> orderStore,
            AtomicInteger idSequence,
            boolean expectOrderLookup
    ) {
        when(appUserRepository.findById(restaurantId)).thenReturn(Optional.of(restaurantUser));
        when(idempotencyKeyRepository.findByCustomerIdAndIdempotencyKey(any(UUID.class), any(String.class)))
                .thenAnswer(invocation -> {
                    UUID custId = invocation.getArgument(0);
                    String key = invocation.getArgument(1);
                    return Optional.ofNullable(keyStore.get(custId + ":" + key));
                });
        when(orderRepository.saveAndFlush(any(Order.class))).thenAnswer(invocation -> {
            Order order = invocation.getArgument(0);
            order.setId(UUID.randomUUID());
            order.setCreatedAt(LocalDateTime.now());
            orderStore.put(order.getId(), order);
            idSequence.incrementAndGet();
            return order;
        });
        if (expectOrderLookup) {
            when(orderRepository.findById(any(UUID.class)))
                    .thenAnswer(invocation -> Optional.ofNullable(orderStore.get(invocation.getArgument(0))));
        }
        when(idempotencyKeyRepository.saveAndFlush(any(OrderIdempotencyKey.class))).thenAnswer(invocation -> {
            OrderIdempotencyKey key = invocation.getArgument(0);
            String composite = key.getCustomerId() + ":" + key.getIdempotencyKey();
            if (keyStore.putIfAbsent(composite, key) != null) {
                throw new DataIntegrityViolationException("uk_order_idempotency_customer_key");
            }
            return key;
        });
    }

    private CustomUserDetails restaurantPrincipal(UUID id) {
        return new CustomUserDetails(
                id,
                "restaurant@example.com",
                "bcrypt-hash",
                List.of(new SimpleGrantedAuthority("ROLE_RESTAURANT"))
        );
    }

    private Order orderWithStatus(UUID orderId, UUID ownerRestaurantId, OrderStatus status) {
        Order order = new Order(
                customerId,
                ownerRestaurantId,
                status,
                new BigDecimal("300.00"),
                "123 Main St",
                12.9716,
                77.5946
        );
        order.setId(orderId);
        order.setCreatedAt(LocalDateTime.now());
        order.setUpdatedAt(LocalDateTime.now());
        order.setVersion(0L);
        return order;
    }

    @Test
    void restaurantSuccessfullyAcceptsItsOwnPlacedOrder() {
        UUID orderId = UUID.randomUUID();
        Order order = orderWithStatus(orderId, restaurantId, OrderStatus.PLACED);
        order.setPaymentStatus(PaymentStatus.PAID);
        when(orderRepository.findById(orderId)).thenReturn(Optional.of(order));
        when(orderRepository.saveAndFlush(order)).thenReturn(order);

        OrderResponse response = orderService.updateOrderStatus(
                restaurantPrincipal(restaurantId),
                orderId,
                new UpdateOrderStatusRequest(OrderStatus.ACCEPTED)
        );

        assertEquals(orderId, response.getOrderId());
        assertEquals(OrderStatus.ACCEPTED, response.getStatus());
        verify(orderRepository).saveAndFlush(order);
    }

    @Test
    void restaurantCannotAcceptUnpaidPlacedOrder() {
        UUID orderId = UUID.randomUUID();
        Order order = orderWithStatus(orderId, restaurantId, OrderStatus.PLACED);
        assertEquals(PaymentStatus.PENDING, order.getPaymentStatus());
        when(orderRepository.findById(orderId)).thenReturn(Optional.of(order));

        assertThrows(
                InvalidOrderStatusTransitionException.class,
                () -> orderService.updateOrderStatus(
                        restaurantPrincipal(restaurantId),
                        orderId,
                        new UpdateOrderStatusRequest(OrderStatus.ACCEPTED)
                )
        );
        verify(orderRepository, never()).saveAndFlush(any(Order.class));
        verify(applicationEventPublisher, never()).publishEvent(any(OrderStatusChangedEvent.class));
    }

    @Test
    void restaurantSuccessfullyMarksItsOwnAcceptedOrderReady() {
        UUID orderId = UUID.randomUUID();
        Order order = orderWithStatus(orderId, restaurantId, OrderStatus.ACCEPTED);
        RestaurantLocation restaurantLocation = new RestaurantLocation(restaurantId, 28.5355, 77.3910);
        when(orderRepository.findById(orderId)).thenReturn(Optional.of(order));
        when(orderRepository.saveAndFlush(order)).thenReturn(order);
        when(restaurantLocationRepository.findById(restaurantId)).thenReturn(Optional.of(restaurantLocation));

        OrderResponse response = orderService.updateOrderStatus(
                restaurantPrincipal(restaurantId),
                orderId,
                new UpdateOrderStatusRequest(OrderStatus.READY)
        );

        assertEquals(OrderStatus.READY, response.getStatus());
        verify(orderRepository).saveAndFlush(order);

        ArgumentCaptor<OrderReadyEvent> eventCaptor = ArgumentCaptor.forClass(OrderReadyEvent.class);
        verify(dispatchEventPublisher).publishOrderReady(eventCaptor.capture());
        assertEquals(28.5355, eventCaptor.getValue().latitude());
        assertEquals(77.3910, eventCaptor.getValue().longitude());
        assertNotEquals(order.getDeliveryLatitude(), eventCaptor.getValue().latitude());
        assertNotEquals(order.getDeliveryLongitude(), eventCaptor.getValue().longitude());
    }

    @Test
    void readyOrderWithMissingRestaurantLocationDoesNotPublishDeliveryCoordinates() {
        UUID orderId = UUID.randomUUID();
        Order order = orderWithStatus(orderId, restaurantId, OrderStatus.ACCEPTED);
        when(orderRepository.findById(orderId)).thenReturn(Optional.of(order));
        when(orderRepository.saveAndFlush(order)).thenReturn(order);
        when(restaurantLocationRepository.findById(restaurantId)).thenReturn(Optional.empty());

        OrderResponse response = orderService.updateOrderStatus(
                restaurantPrincipal(restaurantId),
                orderId,
                new UpdateOrderStatusRequest(OrderStatus.READY)
        );

        assertEquals(OrderStatus.READY, response.getStatus());
        verify(dispatchEventPublisher, never()).publishOrderReady(any(OrderReadyEvent.class));
    }

    @Test
    void assignedRiderCanPickUpAndDeliverOrderAndReleaseCapacity() {
        UUID orderId = UUID.randomUUID();
        UUID riderId = UUID.randomUUID();
        CustomUserDetails riderPrincipal = new CustomUserDetails(
                riderId,
                "rider@example.com",
                "bcrypt-hash",
                List.of(new SimpleGrantedAuthority("ROLE_RIDER"))
        );

        Order order = orderWithStatus(orderId, restaurantId, OrderStatus.READY);
        order.setAssignedRiderId(riderId);
        when(orderRepository.findById(orderId)).thenReturn(Optional.of(order));
        when(orderRepository.saveAndFlush(order)).thenReturn(order);

        OrderResponse pickedUp = orderService.updateOrderStatus(
                riderPrincipal,
                orderId,
                new UpdateOrderStatusRequest(OrderStatus.PICKED_UP)
        );
        assertEquals(OrderStatus.PICKED_UP, pickedUp.getStatus());

        OrderResponse delivered = orderService.updateOrderStatus(
                riderPrincipal,
                orderId,
                new UpdateOrderStatusRequest(OrderStatus.DELIVERED)
        );
        assertEquals(OrderStatus.DELIVERED, delivered.getStatus());
        verify(riderDispatchProfileRepository).tryDecrementActiveOrders(any(UUID.class), any(LocalDateTime.class));
    }

    @Test
    void restaurantCannotUpdateAnotherRestaurantsOrder() {
        UUID orderId = UUID.randomUUID();
        UUID otherRestaurantId = UUID.randomUUID();
        Order order = orderWithStatus(orderId, otherRestaurantId, OrderStatus.PLACED);
        when(orderRepository.findById(orderId)).thenReturn(Optional.of(order));

        assertThrows(
                AccessDeniedException.class,
                () -> orderService.updateOrderStatus(
                        restaurantPrincipal(restaurantId),
                        orderId,
                        new UpdateOrderStatusRequest(OrderStatus.ACCEPTED)
                )
        );
        verify(orderRepository, never()).saveAndFlush(any(Order.class));
    }

    @Test
    void customerCannotUpdateOrderStatus() {
        UUID orderId = UUID.randomUUID();

        assertThrows(
                AccessDeniedException.class,
                () -> orderService.updateOrderStatus(
                        customerPrincipal,
                        orderId,
                        new UpdateOrderStatusRequest(OrderStatus.ACCEPTED)
                )
        );
        verify(orderRepository, never()).findById(any(UUID.class));
        verify(orderRepository, never()).saveAndFlush(any(Order.class));
    }

    @Test
    void adminCannotUpdateOrderStatusUnderLeastPrivilegePolicy() {
        UUID orderId = UUID.randomUUID();
        CustomUserDetails adminPrincipal = new CustomUserDetails(
                UUID.randomUUID(),
                "admin@example.com",
                "bcrypt-hash",
                List.of(new SimpleGrantedAuthority("ROLE_ADMIN"))
        );

        assertThrows(
                AccessDeniedException.class,
                () -> orderService.updateOrderStatus(
                        adminPrincipal,
                        orderId,
                        new UpdateOrderStatusRequest(OrderStatus.ACCEPTED)
                )
        );
        verify(orderRepository, never()).saveAndFlush(any(Order.class));
    }

    @Test
    void riderCannotUpdateUnassignedOrder() {
        UUID orderId = UUID.randomUUID();
        Order order = orderWithStatus(orderId, restaurantId, OrderStatus.READY);
        CustomUserDetails riderPrincipal = new CustomUserDetails(
                UUID.randomUUID(),
                "rider@example.com",
                "bcrypt-hash",
                List.of(new SimpleGrantedAuthority("ROLE_RIDER"))
        );
        when(orderRepository.findById(orderId)).thenReturn(Optional.of(order));

        assertThrows(
                AccessDeniedException.class,
                () -> orderService.updateOrderStatus(
                        riderPrincipal,
                        orderId,
                        new UpdateOrderStatusRequest(OrderStatus.PICKED_UP)
                )
        );
        verify(orderRepository, never()).saveAndFlush(any(Order.class));
    }

    @Test
    void restaurantCannotSkipStatusOrRepeatTransitionOrCancel() {
        UUID orderId = UUID.randomUUID();
        Order placedOrder = orderWithStatus(orderId, restaurantId, OrderStatus.PLACED);
        when(orderRepository.findById(orderId)).thenReturn(Optional.of(placedOrder));

        assertThrows(
                InvalidOrderStatusTransitionException.class,
                () -> orderService.updateOrderStatus(
                        restaurantPrincipal(restaurantId),
                        orderId,
                        new UpdateOrderStatusRequest(OrderStatus.READY)
                )
        );
        assertThrows(
                InvalidOrderStatusTransitionException.class,
                () -> orderService.updateOrderStatus(
                        restaurantPrincipal(restaurantId),
                        orderId,
                        new UpdateOrderStatusRequest(OrderStatus.PLACED)
                )
        );
        assertThrows(
                InvalidOrderStatusTransitionException.class,
                () -> orderService.updateOrderStatus(
                        restaurantPrincipal(restaurantId),
                        orderId,
                        new UpdateOrderStatusRequest(OrderStatus.CANCELLED)
                )
        );
        verify(orderRepository, never()).saveAndFlush(any(Order.class));
    }

    @Test
    void backwardTransitionIsRejected() {
        UUID orderId = UUID.randomUUID();
        Order acceptedOrder = orderWithStatus(orderId, restaurantId, OrderStatus.ACCEPTED);
        when(orderRepository.findById(orderId)).thenReturn(Optional.of(acceptedOrder));

        assertThrows(
                InvalidOrderStatusTransitionException.class,
                () -> orderService.updateOrderStatus(
                        restaurantPrincipal(restaurantId),
                        orderId,
                        new UpdateOrderStatusRequest(OrderStatus.PLACED)
                )
        );
        verify(orderRepository, never()).saveAndFlush(any(Order.class));
    }

    @Test
    void deliveredAndCancelledOrdersCannotBeUpdated() {
        UUID deliveredOrderId = UUID.randomUUID();
        UUID cancelledOrderId = UUID.randomUUID();
        when(orderRepository.findById(deliveredOrderId))
                .thenReturn(Optional.of(orderWithStatus(deliveredOrderId, restaurantId, OrderStatus.DELIVERED)));
        when(orderRepository.findById(cancelledOrderId))
                .thenReturn(Optional.of(orderWithStatus(cancelledOrderId, restaurantId, OrderStatus.CANCELLED)));

        assertThrows(
                InvalidOrderStatusTransitionException.class,
                () -> orderService.updateOrderStatus(
                        restaurantPrincipal(restaurantId),
                        deliveredOrderId,
                        new UpdateOrderStatusRequest(OrderStatus.ACCEPTED)
                )
        );
        assertThrows(
                InvalidOrderStatusTransitionException.class,
                () -> orderService.updateOrderStatus(
                        restaurantPrincipal(restaurantId),
                        cancelledOrderId,
                        new UpdateOrderStatusRequest(OrderStatus.ACCEPTED)
                )
        );
        verify(orderRepository, never()).saveAndFlush(any(Order.class));
    }

    @Test
    void restaurantCannotPerformRiderOnlyTransition() {
        UUID orderId = UUID.randomUUID();
        Order readyOrder = orderWithStatus(orderId, restaurantId, OrderStatus.READY);
        when(orderRepository.findById(orderId)).thenReturn(Optional.of(readyOrder));

        assertThrows(
                AccessDeniedException.class,
                () -> orderService.updateOrderStatus(
                        restaurantPrincipal(restaurantId),
                        orderId,
                        new UpdateOrderStatusRequest(OrderStatus.PICKED_UP)
                )
        );
        verify(orderRepository, never()).saveAndFlush(any(Order.class));
    }

    @Test
    void concurrentStatusUpdateThrowsOrderConflictException() {
        UUID orderId = UUID.randomUUID();
        Order order = orderWithStatus(orderId, restaurantId, OrderStatus.PLACED);
        order.setPaymentStatus(PaymentStatus.PAID);
        when(orderRepository.findById(orderId)).thenReturn(Optional.of(order));
        when(orderRepository.saveAndFlush(order))
                .thenThrow(new ObjectOptimisticLockingFailureException(Order.class, orderId));

        assertThrows(
                OrderConflictException.class,
                () -> orderService.updateOrderStatus(
                        restaurantPrincipal(restaurantId),
                        orderId,
                        new UpdateOrderStatusRequest(OrderStatus.ACCEPTED)
                )
        );
    }

    @Test
    void customerCanGetOwnOrderById() {
        UUID orderId = UUID.randomUUID();
        Order order = orderWithStatus(orderId, restaurantId, OrderStatus.PLACED);
        when(orderRepository.findById(orderId)).thenReturn(Optional.of(order));

        OrderResponse response = orderService.getOrderById(customerPrincipal, orderId);

        assertEquals(orderId, response.getOrderId());
        assertEquals(customerId, response.getCustomerId());
        assertEquals(restaurantId, response.getRestaurantId());
        assertEquals(OrderStatus.PLACED, response.getStatus());
        assertEquals(new BigDecimal("300.00"), response.getTotalAmount());
    }

    @Test
    void owningRestaurantAssignedRiderAndAdminCanGetOrderById() {
        UUID orderId = UUID.randomUUID();
        UUID riderId = UUID.randomUUID();
        Order order = orderWithStatus(orderId, restaurantId, OrderStatus.READY);
        order.setAssignedRiderId(riderId);
        when(orderRepository.findById(orderId)).thenReturn(Optional.of(order));

        CustomUserDetails assignedRider = new CustomUserDetails(
                riderId, "rider@example.com", "bcrypt-hash", List.of(new SimpleGrantedAuthority("ROLE_RIDER")));
        CustomUserDetails admin = new CustomUserDetails(
                UUID.randomUUID(), "admin@example.com", "bcrypt-hash", List.of(new SimpleGrantedAuthority("ROLE_ADMIN")));

        assertEquals(orderId, orderService.getOrderById(restaurantPrincipal(restaurantId), orderId).getOrderId());
        assertEquals(orderId, orderService.getOrderById(assignedRider, orderId).getOrderId());
        assertEquals(orderId, orderService.getOrderById(admin, orderId).getOrderId());
    }

    @Test
    void unrelatedCustomerRestaurantOrRiderCannotGetOrderById() {
        UUID orderId = UUID.randomUUID();
        Order order = orderWithStatus(orderId, restaurantId, OrderStatus.READY);
        order.setAssignedRiderId(UUID.randomUUID());
        when(orderRepository.findById(orderId)).thenReturn(Optional.of(order));

        CustomUserDetails otherCustomer = new CustomUserDetails(
                UUID.randomUUID(), "other@example.com", "bcrypt-hash", List.of(new SimpleGrantedAuthority("ROLE_CUSTOMER")));
        CustomUserDetails otherRider = new CustomUserDetails(
                UUID.randomUUID(), "rider2@example.com", "bcrypt-hash", List.of(new SimpleGrantedAuthority("ROLE_RIDER")));

        assertThrows(AccessDeniedException.class, () -> orderService.getOrderById(otherCustomer, orderId));
        assertThrows(AccessDeniedException.class, () -> orderService.getOrderById(restaurantPrincipal(UUID.randomUUID()), orderId));
        assertThrows(AccessDeniedException.class, () -> orderService.getOrderById(otherRider, orderId));
    }

    @Test
    void owningRestaurantCanRetryDispatchForUnassignedReadyOrder() {
        UUID orderId = UUID.randomUUID();
        Order order = orderWithStatus(orderId, restaurantId, OrderStatus.READY);
        RestaurantLocation location = new RestaurantLocation(restaurantId, 28.5355, 77.3910);

        when(orderRepository.findById(orderId)).thenReturn(Optional.of(order));
        when(restaurantLocationRepository.findById(restaurantId)).thenReturn(Optional.of(location));

        RedispatchResponse response = orderService.retryDispatch(restaurantPrincipal(restaurantId), orderId);

        assertEquals(orderId, response.orderId());
        assertEquals(restaurantId, response.restaurantId());
        assertEquals("QUEUED", response.dispatchStatus());
        assertNotNull(response.requestedAt());
        assertEquals(OrderStatus.READY, order.getStatus());

        ArgumentCaptor<OrderReadyEvent> eventCaptor = ArgumentCaptor.forClass(OrderReadyEvent.class);
        verify(dispatchEventPublisher).publishOrderReady(eventCaptor.capture());
        assertEquals(orderId, eventCaptor.getValue().orderId());
        assertEquals(28.5355, eventCaptor.getValue().latitude());
        assertEquals(77.3910, eventCaptor.getValue().longitude());
        verify(orderRepository, never()).saveAndFlush(any(Order.class));
    }

    @Test
    void adminCanRetryDispatchForUnassignedReadyOrder() {
        UUID orderId = UUID.randomUUID();
        Order order = orderWithStatus(orderId, restaurantId, OrderStatus.READY);
        RestaurantLocation location = new RestaurantLocation(restaurantId, 28.5355, 77.3910);
        CustomUserDetails admin = new CustomUserDetails(
                UUID.randomUUID(), "admin@example.com", "bcrypt-hash", List.of(new SimpleGrantedAuthority("ROLE_ADMIN")));

        when(orderRepository.findById(orderId)).thenReturn(Optional.of(order));
        when(restaurantLocationRepository.findById(restaurantId)).thenReturn(Optional.of(location));

        RedispatchResponse response = orderService.retryDispatch(admin, orderId);

        assertEquals("QUEUED", response.dispatchStatus());
        verify(dispatchEventPublisher).publishOrderReady(any(OrderReadyEvent.class));
        verify(orderRepository, never()).saveAndFlush(any(Order.class));
    }

    @Test
    void nonOwningRestaurantCustomerAndRiderCannotRetryDispatch() {
        UUID orderId = UUID.randomUUID();
        Order order = orderWithStatus(orderId, restaurantId, OrderStatus.READY);
        when(orderRepository.findById(orderId)).thenReturn(Optional.of(order));

        CustomUserDetails rider = new CustomUserDetails(
                UUID.randomUUID(), "rider@example.com", "bcrypt-hash", List.of(new SimpleGrantedAuthority("ROLE_RIDER")));

        assertThrows(AccessDeniedException.class, () -> orderService.retryDispatch(restaurantPrincipal(UUID.randomUUID()), orderId));
        assertThrows(AccessDeniedException.class, () -> orderService.retryDispatch(customerPrincipal, orderId));
        assertThrows(AccessDeniedException.class, () -> orderService.retryDispatch(rider, orderId));
        verify(dispatchEventPublisher, never()).publishOrderReady(any(OrderReadyEvent.class));
    }

    @Test
    void retryDispatchRejectsNonReadyOrderAndAssignedOrder() {
        UUID placedOrderId = UUID.randomUUID();
        UUID assignedOrderId = UUID.randomUUID();
        Order assignedOrder = orderWithStatus(assignedOrderId, restaurantId, OrderStatus.READY);
        assignedOrder.setAssignedRiderId(UUID.randomUUID());

        when(orderRepository.findById(placedOrderId))
                .thenReturn(Optional.of(orderWithStatus(placedOrderId, restaurantId, OrderStatus.PLACED)));
        when(orderRepository.findById(assignedOrderId))
                .thenReturn(Optional.of(assignedOrder));

        assertThrows(
                InvalidOrderStatusTransitionException.class,
                () -> orderService.retryDispatch(restaurantPrincipal(restaurantId), placedOrderId)
        );
        assertThrows(
                OrderAlreadyAssignedException.class,
                () -> orderService.retryDispatch(restaurantPrincipal(restaurantId), assignedOrderId)
        );
        verify(dispatchEventPublisher, never()).publishOrderReady(any(OrderReadyEvent.class));
    }

    @Test
    void retryDispatchRejectsMissingRestaurantLocation() {
        UUID orderId = UUID.randomUUID();
        Order order = orderWithStatus(orderId, restaurantId, OrderStatus.READY);
        when(orderRepository.findById(orderId)).thenReturn(Optional.of(order));
        when(restaurantLocationRepository.findById(restaurantId)).thenReturn(Optional.empty());

        assertThrows(
                MissingRestaurantLocationException.class,
                () -> orderService.retryDispatch(restaurantPrincipal(restaurantId), orderId)
        );
        verify(dispatchEventPublisher, never()).publishOrderReady(any(OrderReadyEvent.class));
    }

    @Test
    void retryDispatchThrowsNotFoundWhenOrderDoesNotExist() {
        UUID orderId = UUID.randomUUID();
        when(orderRepository.findById(orderId)).thenReturn(Optional.empty());

        assertThrows(
                OrderNotFoundException.class,
                () -> orderService.retryDispatch(restaurantPrincipal(restaurantId), orderId)
        );
    }

    @Test
    void concurrentRetryDispatchRequestsNeverMutateOrderStatus() throws Exception {
        UUID orderId = UUID.randomUUID();
        Order order = orderWithStatus(orderId, restaurantId, OrderStatus.READY);
        RestaurantLocation location = new RestaurantLocation(restaurantId, 28.5355, 77.3910);

        when(orderRepository.findById(orderId)).thenReturn(Optional.of(order));
        when(restaurantLocationRepository.findById(restaurantId)).thenReturn(Optional.of(location));

        CountDownLatch ready = new CountDownLatch(2);
        CountDownLatch start = new CountDownLatch(1);
        ExecutorService executor = Executors.newFixedThreadPool(2);
        try {
            Future<RedispatchResponse> f1 = executor.submit(() -> {
                ready.countDown();
                start.await();
                return orderService.retryDispatch(restaurantPrincipal(restaurantId), orderId);
            });
            Future<RedispatchResponse> f2 = executor.submit(() -> {
                ready.countDown();
                start.await();
                return orderService.retryDispatch(restaurantPrincipal(restaurantId), orderId);
            });

            ready.await();
            start.countDown();

            assertEquals("QUEUED", f1.get().dispatchStatus());
            assertEquals("QUEUED", f2.get().dispatchStatus());
            assertEquals(OrderStatus.READY, order.getStatus());
            verify(dispatchEventPublisher, org.mockito.Mockito.times(2)).publishOrderReady(any(OrderReadyEvent.class));
            verify(orderRepository, never()).saveAndFlush(any(Order.class));
        } finally {
            executor.shutdownNow();
        }
    }

    @Test
    void getOrderByIdThrowsNotFoundWhenOrderDoesNotExist() {
        UUID orderId = UUID.randomUUID();
        when(orderRepository.findById(orderId)).thenReturn(Optional.empty());

        assertThrows(OrderNotFoundException.class, () -> orderService.getOrderById(customerPrincipal, orderId));
    }

    @Test
    void updateOrderStatusThrowsNotFoundWhenOrderDoesNotExist() {
        UUID orderId = UUID.randomUUID();
        when(orderRepository.findById(orderId)).thenReturn(Optional.empty());

        assertThrows(
                OrderNotFoundException.class,
                () -> orderService.updateOrderStatus(
                        restaurantPrincipal(restaurantId),
                        orderId,
                        new UpdateOrderStatusRequest(OrderStatus.ACCEPTED)
                )
        );
        verify(applicationEventPublisher, never()).publishEvent(any(OrderStatusChangedEvent.class));
    }

    private static final class NoOpTransactionManager implements PlatformTransactionManager {

        @Override
        public TransactionStatus getTransaction(TransactionDefinition definition) {
            return new SimpleTransactionStatus();
        }

        @Override
        public void commit(TransactionStatus status) {
        }

        @Override
        public void rollback(TransactionStatus status) {
        }
    }
}
