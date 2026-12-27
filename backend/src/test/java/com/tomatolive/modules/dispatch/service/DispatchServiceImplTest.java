package com.tomatolive.modules.dispatch.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.tomatolive.modules.dispatch.config.DispatchProperties;
import com.tomatolive.modules.dispatch.dto.OfferActionResponse;
import com.tomatolive.modules.dispatch.dto.RiderOffersResponse;
import com.tomatolive.modules.dispatch.entity.RiderDispatchProfile;
import com.tomatolive.modules.dispatch.entity.RiderOffer;
import com.tomatolive.modules.dispatch.enums.OfferStatus;
import com.tomatolive.modules.dispatch.event.OrderReadyEvent;
import com.tomatolive.modules.dispatch.exception.MissingRestaurantLocationException;
import com.tomatolive.modules.dispatch.exception.OfferExpiredException;
import com.tomatolive.modules.dispatch.exception.OrderAlreadyAssignedException;
import com.tomatolive.modules.dispatch.exception.RiderCapacityExceededException;
import com.tomatolive.modules.dispatch.messaging.OrderDispatchEventPublisher;
import com.tomatolive.modules.dispatch.repository.RiderDispatchProfileRepository;
import com.tomatolive.modules.dispatch.repository.RiderOfferRepository;
import com.tomatolive.modules.order.entity.Order;
import com.tomatolive.modules.order.enums.OrderStatus;
import com.tomatolive.modules.order.repository.OrderRepository;
import com.tomatolive.modules.restaurant.entity.RestaurantLocation;
import com.tomatolive.modules.restaurant.repository.RestaurantLocationRepository;
import com.tomatolive.modules.rider.dto.NearbyRiderResponse;
import com.tomatolive.modules.rider.service.RiderLocationService;
import com.tomatolive.modules.tracking.event.OrderRiderAssignedEvent;
import com.tomatolive.security.CustomUserDetails;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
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
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.support.SimpleTransactionStatus;

@ExtendWith(MockitoExtension.class)
class DispatchServiceImplTest {

    private static final double RESTAURANT_LAT = 28.5355;
    private static final double RESTAURANT_LON = 77.3910;
    private static final double DELIVERY_LAT = 28.6139;
    private static final double DELIVERY_LON = 77.2090;

    @Mock
    private OrderRepository orderRepository;

    @Mock
    private RiderOfferRepository offerRepository;

    @Mock
    private RiderDispatchProfileRepository profileRepository;

    @Mock
    private RestaurantLocationRepository restaurantLocationRepository;

    @Mock
    private RiderLocationService riderLocationService;

    @Mock
    private OrderDispatchEventPublisher eventPublisher;

    @Mock
    private ApplicationEventPublisher applicationEventPublisher;

    private MutableClock clock;
    private DispatchProperties properties;
    private DispatchServiceImpl dispatchService;

    @BeforeEach
    void setUp() {
        clock = new MutableClock(Instant.parse("2026-12-23T04:15:00Z"));
        properties = new DispatchProperties(5.0, 20, 30, 1);
        dispatchService = new DispatchServiceImpl(
                orderRepository,
                offerRepository,
                profileRepository,
                restaurantLocationRepository,
                riderLocationService,
                eventPublisher,
                applicationEventPublisher,
                properties,
                new NoOpTransactionManager(),
                clock
        );
    }

    private RestaurantLocation restaurantLocationFor(Order order) {
        return new RestaurantLocation(order.getRestaurantId(), RESTAURANT_LAT, RESTAURANT_LON);
    }

    private Order readyOrder(UUID orderId) {
        Order order = new Order(
                UUID.randomUUID(),
                UUID.randomUUID(),
                OrderStatus.READY,
                new BigDecimal("420.00"),
                "42 MG Road",
                28.6139,
                77.2090
        );
        order.setId(orderId);
        return order;
    }

    private CustomUserDetails riderPrincipal(UUID riderId) {
        return new CustomUserDetails(
                riderId,
                "rider@example.com",
                "bcrypt-hash",
                List.of(new SimpleGrantedAuthority("ROLE_RIDER"))
        );
    }

    private OrderReadyEvent readyEvent(Order order) {
        return new OrderReadyEvent(
                order.getId(),
                order.getRestaurantId(),
                order.getDeliveryLatitude(),
                order.getDeliveryLongitude(),
                clock.instant()
        );
    }

    @Test
    void selectsNearestEligibleOnlineRiderWithCapacityAndCreatesThirtySecondOffer() {
        UUID orderId = UUID.randomUUID();
        Order order = readyOrder(orderId);
        UUID fullRider = UUID.randomUUID();
        UUID nearestEligible = UUID.randomUUID();
        UUID fartherEligible = UUID.randomUUID();

        when(orderRepository.findByIdForUpdate(orderId)).thenReturn(Optional.of(order));
        when(restaurantLocationRepository.findById(order.getRestaurantId()))
                .thenReturn(Optional.of(restaurantLocationFor(order)));
        when(offerRepository.findByOrderId(orderId)).thenReturn(List.of());
        when(offerRepository.existsByOrderIdAndStatus(orderId, OfferStatus.PENDING)).thenReturn(false);

        when(riderLocationService.findNearbyOnlineRiders(RESTAURANT_LAT, RESTAURANT_LON, 5.0, 20))
                .thenReturn(List.of(
                        new NearbyRiderResponse(fullRider, 28.5362, 77.3913, 0.4, clock.instant()),
                        new NearbyRiderResponse(nearestEligible, 28.5370, 77.3920, 0.8, clock.instant()),
                        new NearbyRiderResponse(fartherEligible, 28.5450, 77.4000, 1.9, clock.instant())
                ));

        when(profileRepository.findAllById(List.of(fullRider, nearestEligible, fartherEligible)))
                .thenReturn(List.of(
                        new RiderDispatchProfile(fullRider, 1, 1),
                        new RiderDispatchProfile(nearestEligible, 1, 0),
                        new RiderDispatchProfile(fartherEligible, 1, 0)
                ));
        when(offerRepository.countPendingOffersByRiderIds(
                eq(List.of(fullRider, nearestEligible, fartherEligible)), eq(OfferStatus.PENDING), any(LocalDateTime.class)))
                .thenReturn(List.of());

        when(offerRepository.saveAndFlush(any(RiderOffer.class))).thenAnswer(invocation -> {
            RiderOffer offer = invocation.getArgument(0);
            offer.setId(UUID.randomUUID());
            return offer;
        });

        dispatchService.processOrderReady(readyEvent(order));

        verify(riderLocationService, never()).isRiderOnline(any(UUID.class));
        verify(profileRepository, org.mockito.Mockito.times(1)).findAllById(any());
        verify(profileRepository, never()).findById(any(UUID.class));
        verify(offerRepository, org.mockito.Mockito.times(1)).countPendingOffersByRiderIds(any(), eq(OfferStatus.PENDING), any(LocalDateTime.class));

        ArgumentCaptor<RiderOffer> captor = ArgumentCaptor.forClass(RiderOffer.class);
        verify(offerRepository).saveAndFlush(captor.capture());

        RiderOffer created = captor.getValue();
        assertEquals(orderId, created.getOrderId());
        assertEquals(nearestEligible, created.getRiderId());
        assertEquals(OfferStatus.PENDING, created.getStatus());
        assertEquals(0.8, created.getDistanceKm());
        assertEquals(LocalDateTime.now(clock).plusSeconds(30), created.getExpiresAt());
    }

    @Test
    void duplicateRabbitMqEventDoesNotCreateDuplicateActivePendingOffer() {
        UUID orderId = UUID.randomUUID();
        Order order = readyOrder(orderId);
        RiderOffer existingPending = new RiderOffer(
                orderId,
                UUID.randomUUID(),
                OfferStatus.PENDING,
                0.5,
                LocalDateTime.now(clock).plusSeconds(20)
        );
        existingPending.setId(UUID.randomUUID());

        when(orderRepository.findByIdForUpdate(orderId)).thenReturn(Optional.of(order));
        when(offerRepository.findByOrderId(orderId)).thenReturn(List.of(existingPending));

        dispatchService.processOrderReady(readyEvent(order));

        verify(riderLocationService, never()).findNearbyOnlineRiders(any(Double.class), any(Double.class), any(Double.class), any(Integer.class));
        verify(offerRepository, never()).saveAndFlush(any(RiderOffer.class));
    }

    @Test
    void suppressesUniqueConstraintRaceOnConcurrentOfferInsert() {
        UUID orderId = UUID.randomUUID();
        Order order = readyOrder(orderId);
        UUID riderId = UUID.randomUUID();

        when(orderRepository.findByIdForUpdate(orderId)).thenReturn(Optional.of(order));
        when(restaurantLocationRepository.findById(order.getRestaurantId()))
                .thenReturn(Optional.of(restaurantLocationFor(order)));
        when(offerRepository.findByOrderId(orderId)).thenReturn(List.of());
        when(offerRepository.existsByOrderIdAndStatus(orderId, OfferStatus.PENDING)).thenReturn(false);
        when(riderLocationService.findNearbyOnlineRiders(RESTAURANT_LAT, RESTAURANT_LON, 5.0, 20))
                .thenReturn(List.of(new NearbyRiderResponse(riderId, 28.5360, 77.3911, 0.2, clock.instant())));
        when(profileRepository.findAllById(List.of(riderId)))
                .thenReturn(List.of(new RiderDispatchProfile(riderId, 1, 0)));
        when(offerRepository.countPendingOffersByRiderIds(eq(List.of(riderId)), eq(OfferStatus.PENDING), any(LocalDateTime.class)))
                .thenReturn(List.of());
        when(offerRepository.saveAndFlush(any(RiderOffer.class)))
                .thenThrow(new DataIntegrityViolationException("uk_rider_offers_one_pending_per_order"));

        dispatchService.processOrderReady(readyEvent(order));
        verify(offerRepository).saveAndFlush(any(RiderOffer.class));
    }

    @Test
    void acceptOfferAtomicallyAssignsOrderAndReservesCapacity() {
        UUID orderId = UUID.randomUUID();
        UUID riderId = UUID.randomUUID();
        UUID offerId = UUID.randomUUID();
        Order order = readyOrder(orderId);
        RiderOffer offer = new RiderOffer(orderId, riderId, OfferStatus.PENDING, 0.5, LocalDateTime.now(clock).plusSeconds(20));
        offer.setId(offerId);

        when(offerRepository.findByIdForUpdate(offerId)).thenReturn(Optional.of(offer));
        when(orderRepository.findByIdForUpdate(orderId)).thenReturn(Optional.of(order));
        when(profileRepository.findById(riderId)).thenReturn(Optional.of(new RiderDispatchProfile(riderId, 1, 0)));
        when(profileRepository.tryIncrementActiveOrders(eq(riderId), any(LocalDateTime.class))).thenReturn(1);
        when(offerRepository.saveAndFlush(offer)).thenReturn(offer);
        when(orderRepository.saveAndFlush(order)).thenReturn(order);

        OfferActionResponse response = dispatchService.acceptOffer(riderPrincipal(riderId), riderId, offerId);

        assertEquals(OfferStatus.ACCEPTED, response.status());
        assertEquals(OfferStatus.ACCEPTED, offer.getStatus());
        assertEquals(riderId, order.getAssignedRiderId());
        verify(profileRepository).tryIncrementActiveOrders(eq(riderId), any(LocalDateTime.class));
    }

    @Test
    void acceptExpiredOfferMarksExpiredPublishesFallbackAndThrows() {
        UUID orderId = UUID.randomUUID();
        UUID riderId = UUID.randomUUID();
        UUID offerId = UUID.randomUUID();
        Order order = readyOrder(orderId);
        RiderOffer expiredOffer = new RiderOffer(
                orderId,
                riderId,
                OfferStatus.PENDING,
                0.5,
                LocalDateTime.now(clock).minusSeconds(1)
        );
        expiredOffer.setId(offerId);

        when(offerRepository.findByIdForUpdate(offerId)).thenReturn(Optional.of(expiredOffer));
        when(offerRepository.saveAndFlush(expiredOffer)).thenReturn(expiredOffer);
        when(orderRepository.findById(orderId)).thenReturn(Optional.of(order));
        when(restaurantLocationRepository.findById(order.getRestaurantId()))
                .thenReturn(Optional.of(restaurantLocationFor(order)));

        assertThrows(
                OfferExpiredException.class,
                () -> dispatchService.acceptOffer(riderPrincipal(riderId), riderId, offerId)
        );

        assertEquals(OfferStatus.EXPIRED, expiredOffer.getStatus());
        ArgumentCaptor<OrderReadyEvent> fallbackCaptor = ArgumentCaptor.forClass(OrderReadyEvent.class);
        verify(eventPublisher).publishOrderReady(fallbackCaptor.capture());
        assertEquals(RESTAURANT_LAT, fallbackCaptor.getValue().latitude());
        assertEquals(RESTAURANT_LON, fallbackCaptor.getValue().longitude());
        verify(orderRepository, never()).saveAndFlush(any(Order.class));
    }

    @Test
    void rejectOfferMarksRejectedAndPublishesFallbackEvent() {
        UUID orderId = UUID.randomUUID();
        UUID riderId = UUID.randomUUID();
        UUID offerId = UUID.randomUUID();
        Order order = readyOrder(orderId);
        RiderOffer offer = new RiderOffer(orderId, riderId, OfferStatus.PENDING, 0.5, LocalDateTime.now(clock).plusSeconds(20));
        offer.setId(offerId);

        when(offerRepository.findByIdForUpdate(offerId)).thenReturn(Optional.of(offer));
        when(offerRepository.saveAndFlush(offer)).thenReturn(offer);
        when(orderRepository.findById(orderId)).thenReturn(Optional.of(order));
        when(restaurantLocationRepository.findById(order.getRestaurantId()))
                .thenReturn(Optional.of(restaurantLocationFor(order)));

        OfferActionResponse response = dispatchService.rejectOffer(riderPrincipal(riderId), riderId, offerId);

        assertEquals(OfferStatus.REJECTED, response.status());
        assertEquals(OfferStatus.REJECTED, offer.getStatus());
        ArgumentCaptor<OrderReadyEvent> fallbackCaptor = ArgumentCaptor.forClass(OrderReadyEvent.class);
        verify(eventPublisher).publishOrderReady(fallbackCaptor.capture());
        assertEquals(RESTAURANT_LAT, fallbackCaptor.getValue().latitude());
        assertEquals(RESTAURANT_LON, fallbackCaptor.getValue().longitude());
    }

    @Test
    void riderCannotRespondToAnotherRidersOffer() {
        UUID riderA = UUID.randomUUID();
        UUID riderB = UUID.randomUUID();
        UUID offerId = UUID.randomUUID();
        RiderOffer offer = new RiderOffer(UUID.randomUUID(), riderB, OfferStatus.PENDING, 0.5, LocalDateTime.now(clock).plusSeconds(20));
        offer.setId(offerId);

        when(offerRepository.findByIdForUpdate(offerId)).thenReturn(Optional.of(offer));

        assertThrows(
                AccessDeniedException.class,
                () -> dispatchService.acceptOffer(riderPrincipal(riderA), riderA, offerId)
        );
    }

    @Test
    void expireOverdueOffersTriggersFallbackForNextCandidate() {
        UUID orderId = UUID.randomUUID();
        UUID offerId = UUID.randomUUID();
        Order order = readyOrder(orderId);
        RiderOffer overdue = new RiderOffer(orderId, UUID.randomUUID(), OfferStatus.PENDING, 0.5, LocalDateTime.now(clock).minusSeconds(5));
        overdue.setId(offerId);

        when(offerRepository.findByStatusAndExpiresAtLessThanEqual(eq(OfferStatus.PENDING), any(LocalDateTime.class)))
                .thenReturn(List.of(overdue));
        when(offerRepository.findByIdForUpdate(offerId)).thenReturn(Optional.of(overdue));
        when(offerRepository.saveAndFlush(overdue)).thenReturn(overdue);
        when(orderRepository.findById(orderId)).thenReturn(Optional.of(order));
        when(restaurantLocationRepository.findById(order.getRestaurantId()))
                .thenReturn(Optional.of(restaurantLocationFor(order)));

        int expiredCount = dispatchService.expireOverdueOffers();

        assertEquals(1, expiredCount);
        assertEquals(OfferStatus.EXPIRED, overdue.getStatus());
        verify(eventPublisher).publishOrderReady(any(OrderReadyEvent.class));
    }

    @Test
    void getPendingOffersExcludesAndExpiresOverdueOffers() {
        UUID riderId = UUID.randomUUID();
        UUID activeOrderId = UUID.randomUUID();
        UUID expiredOrderId = UUID.randomUUID();

        RiderOffer active = new RiderOffer(activeOrderId, riderId, OfferStatus.PENDING, 0.5, LocalDateTime.now(clock).plusSeconds(15));
        active.setId(UUID.randomUUID());
        RiderOffer expired = new RiderOffer(expiredOrderId, riderId, OfferStatus.PENDING, 0.7, LocalDateTime.now(clock).minusSeconds(2));
        expired.setId(UUID.randomUUID());

        when(offerRepository.findByRiderIdAndStatusOrderByCreatedAtAsc(riderId, OfferStatus.PENDING))
                .thenReturn(List.of(active, expired));
        when(offerRepository.saveAndFlush(expired)).thenReturn(expired);
        Order expiredOrder = readyOrder(expiredOrderId);
        when(orderRepository.findById(expiredOrderId)).thenReturn(Optional.of(expiredOrder));
        when(restaurantLocationRepository.findById(expiredOrder.getRestaurantId()))
                .thenReturn(Optional.of(restaurantLocationFor(expiredOrder)));

        RiderOffersResponse response = dispatchService.getPendingOffers(riderPrincipal(riderId), riderId);

        assertEquals(1, response.offers().size());
        assertEquals(active.getId(), response.offers().get(0).offerId());
        assertEquals(activeOrderId, response.offers().get(0).orderId());
        assertEquals(OfferStatus.EXPIRED, expired.getStatus());
        verify(eventPublisher).publishOrderReady(any(OrderReadyEvent.class));
    }

    @Test
    void twoRidersAcceptingSameOrderConcurrentlyAssignsOnlyOne() throws Exception {
        UUID orderId = UUID.randomUUID();
        UUID riderA = UUID.randomUUID();
        UUID riderB = UUID.randomUUID();
        UUID offerAId = UUID.randomUUID();
        UUID offerBId = UUID.randomUUID();
        Order order = readyOrder(orderId);
        Object orderRowLock = new Object();

        RiderOffer offerA = new RiderOffer(orderId, riderA, OfferStatus.PENDING, 0.5, LocalDateTime.now(clock).plusSeconds(20));
        offerA.setId(offerAId);
        RiderOffer offerB = new RiderOffer(orderId, riderB, OfferStatus.PENDING, 0.6, LocalDateTime.now(clock).plusSeconds(20));
        offerB.setId(offerBId);

        Map<UUID, RiderOffer> offers = new ConcurrentHashMap<>();
        offers.put(offerAId, offerA);
        offers.put(offerBId, offerB);

        when(offerRepository.findByIdForUpdate(any(UUID.class))).thenAnswer(inv -> Optional.ofNullable(offers.get(inv.getArgument(0))));
        when(orderRepository.findByIdForUpdate(orderId)).thenAnswer(inv -> Optional.of(order));
        when(profileRepository.findById(any(UUID.class))).thenAnswer(inv -> Optional.of(new RiderDispatchProfile(inv.getArgument(0), 1, 0)));
        when(profileRepository.tryIncrementActiveOrders(any(UUID.class), any(LocalDateTime.class))).thenReturn(1);
        when(offerRepository.saveAndFlush(any(RiderOffer.class))).thenAnswer(inv -> inv.getArgument(0));
        when(orderRepository.saveAndFlush(any(Order.class))).thenAnswer(inv -> inv.getArgument(0));

        // Serialize acceptOrder around orderRowLock to model PostgreSQL SELECT ... FOR UPDATE on orders row.
        ExecutorService executor = Executors.newFixedThreadPool(2);
        CountDownLatch ready = new CountDownLatch(2);
        CountDownLatch start = new CountDownLatch(1);
        List<Throwable> errors = new ArrayList<>();
        AtomicInteger successes = new AtomicInteger();

        try {
            Future<?> f1 = executor.submit(() -> {
                ready.countDown();
                start.await();
                synchronized (orderRowLock) {
                    try {
                        dispatchService.acceptOffer(riderPrincipal(riderA), riderA, offerAId);
                        successes.incrementAndGet();
                    } catch (Throwable ex) {
                        errors.add(ex);
                    }
                }
                return null;
            });
            Future<?> f2 = executor.submit(() -> {
                ready.countDown();
                start.await();
                synchronized (orderRowLock) {
                    try {
                        dispatchService.acceptOffer(riderPrincipal(riderB), riderB, offerBId);
                        successes.incrementAndGet();
                    } catch (Throwable ex) {
                        errors.add(ex);
                    }
                }
                return null;
            });

            ready.await();
            start.countDown();
            f1.get();
            f2.get();

            assertEquals(1, successes.get());
            assertEquals(1, errors.size());
            assertTrue(errors.get(0) instanceof OrderAlreadyAssignedException);
        } finally {
            executor.shutdownNow();
        }
    }

    @Test
    void twoOrdersCompetingForFinalRiderCapacitySlotAllowsOnlyOne() throws Exception {
        UUID riderId = UUID.randomUUID();
        UUID order1Id = UUID.randomUUID();
        UUID order2Id = UUID.randomUUID();
        UUID offer1Id = UUID.randomUUID();
        UUID offer2Id = UUID.randomUUID();

        Order order1 = readyOrder(order1Id);
        Order order2 = readyOrder(order2Id);
        RiderOffer offer1 = new RiderOffer(order1Id, riderId, OfferStatus.PENDING, 0.4, LocalDateTime.now(clock).plusSeconds(20));
        offer1.setId(offer1Id);
        RiderOffer offer2 = new RiderOffer(order2Id, riderId, OfferStatus.PENDING, 0.5, LocalDateTime.now(clock).plusSeconds(20));
        offer2.setId(offer2Id);

        Map<UUID, Order> orders = Map.of(order1Id, order1, order2Id, order2);
        Map<UUID, RiderOffer> offers = Map.of(offer1Id, offer1, offer2Id, offer2);
        AtomicInteger activeCount = new AtomicInteger(0);
        int maxCapacity = 1;

        when(offerRepository.findByIdForUpdate(any(UUID.class))).thenAnswer(inv -> Optional.ofNullable(offers.get(inv.getArgument(0))));
        when(orderRepository.findByIdForUpdate(any(UUID.class))).thenAnswer(inv -> Optional.ofNullable(orders.get(inv.getArgument(0))));
        when(profileRepository.findById(riderId)).thenReturn(Optional.of(new RiderDispatchProfile(riderId, maxCapacity, 0)));
        // Models PostgreSQL atomic UPDATE ... WHERE rider_id = :id AND active_order_count < max_capacity.
        when(profileRepository.tryIncrementActiveOrders(eq(riderId), any(LocalDateTime.class))).thenAnswer(inv -> {
            while (true) {
                int current = activeCount.get();
                if (current >= maxCapacity) {
                    return 0;
                }
                if (activeCount.compareAndSet(current, current + 1)) {
                    return 1;
                }
            }
        });
        when(offerRepository.saveAndFlush(any(RiderOffer.class))).thenAnswer(inv -> inv.getArgument(0));
        when(orderRepository.saveAndFlush(any(Order.class))).thenAnswer(inv -> inv.getArgument(0));

        ExecutorService executor = Executors.newFixedThreadPool(2);
        CountDownLatch ready = new CountDownLatch(2);
        CountDownLatch start = new CountDownLatch(1);
        AtomicInteger successes = new AtomicInteger();
        List<Throwable> errors = java.util.Collections.synchronizedList(new ArrayList<>());

        try {
            Future<?> f1 = executor.submit(() -> {
                ready.countDown();
                start.await();
                try {
                    dispatchService.acceptOffer(riderPrincipal(riderId), riderId, offer1Id);
                    successes.incrementAndGet();
                } catch (Throwable ex) {
                    errors.add(ex);
                }
                return null;
            });
            Future<?> f2 = executor.submit(() -> {
                ready.countDown();
                start.await();
                try {
                    dispatchService.acceptOffer(riderPrincipal(riderId), riderId, offer2Id);
                    successes.incrementAndGet();
                } catch (Throwable ex) {
                    errors.add(ex);
                }
                return null;
            });

            ready.await();
            start.countDown();
            f1.get();
            f2.get();

            assertEquals(1, successes.get());
            assertEquals(1, activeCount.get());
            assertEquals(1, errors.size());
            assertTrue(errors.get(0) instanceof RiderCapacityExceededException);
        } finally {
            executor.shutdownNow();
        }
    }

    @Test
    void processOrderReadyPrefersNearestRiderWithUnofferedCapacityOverRiderWithPendingOffer() {
        UUID orderId = UUID.randomUUID();
        Order order = readyOrder(orderId);
        UUID nearestRiderWithPending = UUID.randomUUID();
        UUID secondNearestIdleRider = UUID.randomUUID();
        Instant now = clock.instant();

        when(orderRepository.findByIdForUpdate(orderId)).thenReturn(Optional.of(order));
        when(offerRepository.findByOrderId(orderId)).thenReturn(List.of());
        when(restaurantLocationRepository.findById(order.getRestaurantId()))
                .thenReturn(Optional.of(restaurantLocationFor(order)));
        when(riderLocationService.findNearbyOnlineRiders(
                RESTAURANT_LAT, RESTAURANT_LON, properties.getSearchRadiusKm(), properties.getMaxCandidates()))
                .thenReturn(List.of(
                        new NearbyRiderResponse(nearestRiderWithPending, RESTAURANT_LAT, RESTAURANT_LON, 0.2, now),
                        new NearbyRiderResponse(secondNearestIdleRider, RESTAURANT_LAT + 0.002, RESTAURANT_LON, 0.5, now)
                ));
        when(profileRepository.findAllById(List.of(nearestRiderWithPending, secondNearestIdleRider)))
                .thenReturn(List.of(
                        new RiderDispatchProfile(nearestRiderWithPending, 1, 0),
                        new RiderDispatchProfile(secondNearestIdleRider, 1, 0)
                ));
        // secondNearestIdleRider is intentionally omitted from grouped result -> must default to 0 pending offers.
        when(offerRepository.countPendingOffersByRiderIds(
                eq(List.of(nearestRiderWithPending, secondNearestIdleRider)), eq(OfferStatus.PENDING), any(LocalDateTime.class)))
                .thenReturn(List.of(pendingCountRow(nearestRiderWithPending, 1L)));
        when(offerRepository.existsByOrderIdAndStatus(orderId, OfferStatus.PENDING)).thenReturn(false);
        when(offerRepository.saveAndFlush(any(RiderOffer.class))).thenAnswer(inv -> inv.getArgument(0));

        dispatchService.processOrderReady(readyEvent(order));

        verify(riderLocationService, never()).isRiderOnline(any(UUID.class));
        verify(offerRepository, never()).countByRiderIdAndStatusAndExpiresAtAfter(any(), any(), any());
        ArgumentCaptor<RiderOffer> offerCaptor = ArgumentCaptor.forClass(RiderOffer.class);
        verify(offerRepository).saveAndFlush(offerCaptor.capture());
        assertEquals(secondNearestIdleRider, offerCaptor.getValue().getRiderId());
    }

    @Test
    void processOrderReadyFallsBackToNearestWithAcceptedCapacityWhenAllHavePendingOffers() {
        UUID orderId = UUID.randomUUID();
        Order order = readyOrder(orderId);
        UUID nearestRider = UUID.randomUUID();
        UUID secondRider = UUID.randomUUID();
        Instant now = clock.instant();

        when(orderRepository.findByIdForUpdate(orderId)).thenReturn(Optional.of(order));
        when(offerRepository.findByOrderId(orderId)).thenReturn(List.of());
        when(restaurantLocationRepository.findById(order.getRestaurantId()))
                .thenReturn(Optional.of(restaurantLocationFor(order)));
        when(riderLocationService.findNearbyOnlineRiders(
                RESTAURANT_LAT, RESTAURANT_LON, properties.getSearchRadiusKm(), properties.getMaxCandidates()))
                .thenReturn(List.of(
                        new NearbyRiderResponse(nearestRider, RESTAURANT_LAT, RESTAURANT_LON, 0.2, now),
                        new NearbyRiderResponse(secondRider, RESTAURANT_LAT + 0.002, RESTAURANT_LON, 0.5, now)
                ));
        when(profileRepository.findAllById(List.of(nearestRider, secondRider)))
                .thenReturn(List.of(
                        new RiderDispatchProfile(nearestRider, 1, 0),
                        new RiderDispatchProfile(secondRider, 1, 0)
                ));
        when(offerRepository.countPendingOffersByRiderIds(
                eq(List.of(nearestRider, secondRider)), eq(OfferStatus.PENDING), any(LocalDateTime.class)))
                .thenReturn(List.of(
                        pendingCountRow(nearestRider, 1L),
                        pendingCountRow(secondRider, 1L)
                ));
        when(offerRepository.existsByOrderIdAndStatus(orderId, OfferStatus.PENDING)).thenReturn(false);
        when(offerRepository.saveAndFlush(any(RiderOffer.class))).thenAnswer(inv -> inv.getArgument(0));

        dispatchService.processOrderReady(readyEvent(order));

        ArgumentCaptor<RiderOffer> offerCaptor = ArgumentCaptor.forClass(RiderOffer.class);
        verify(offerRepository).saveAndFlush(offerCaptor.capture());
        assertEquals(nearestRider, offerCaptor.getValue().getRiderId());
    }

    private RiderOfferRepository.RiderPendingOfferCount pendingCountRow(UUID riderId, long count) {
        return new RiderOfferRepository.RiderPendingOfferCount() {
            @Override
            public UUID getRiderId() {
                return riderId;
            }

            @Override
            public long getPendingCount() {
                return count;
            }
        };
    }

    @Test
    void processOrderReadyThrowsWhenRestaurantLocationIsMissingAndNeverSearchesDeliveryCoordinates() {
        UUID orderId = UUID.randomUUID();
        Order order = readyOrder(orderId);
        order.setDeliveryLatitude(DELIVERY_LAT);
        order.setDeliveryLongitude(DELIVERY_LON);

        when(orderRepository.findByIdForUpdate(orderId)).thenReturn(Optional.of(order));
        when(offerRepository.findByOrderId(orderId)).thenReturn(List.of());
        when(restaurantLocationRepository.findById(order.getRestaurantId())).thenReturn(Optional.empty());

        assertThrows(
                MissingRestaurantLocationException.class,
                () -> dispatchService.processOrderReady(readyEvent(order))
        );

        verify(riderLocationService, never()).findNearbyOnlineRiders(any(Double.class), any(Double.class), any(Double.class), any(Integer.class));
        verify(offerRepository, never()).saveAndFlush(any(RiderOffer.class));
    }

    private static final class MutableClock extends Clock {
        private Instant current;

        private MutableClock(Instant initial) {
            this.current = initial;
        }

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return current;
        }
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
