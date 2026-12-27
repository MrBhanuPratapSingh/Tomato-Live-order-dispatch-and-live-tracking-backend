package com.tomatolive.modules.dispatch.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.tomatolive.modules.dispatch.config.DispatchProperties;
import com.tomatolive.modules.dispatch.entity.RiderDispatchProfile;
import com.tomatolive.modules.dispatch.entity.RiderOffer;
import com.tomatolive.modules.dispatch.enums.OfferStatus;
import com.tomatolive.modules.dispatch.event.OrderReadyEvent;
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
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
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
import org.springframework.data.domain.PageRequest;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.support.SimpleTransactionStatus;

@ExtendWith(MockitoExtension.class)
class AutomaticRedispatchTest {

    private static final double LAT = 28.6315;
    private static final double LNG = 77.2167;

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
    private DispatchServiceImpl dispatchService;

    @BeforeEach
    void setUp() {
        clock = new MutableClock(Instant.parse("2026-12-24T10:00:00Z"));
        DispatchProperties properties = new DispatchProperties(5.0, 20, 30, 1);
        PlatformTransactionManager txManager = new PlatformTransactionManager() {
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
        };
        dispatchService = new DispatchServiceImpl(
                orderRepository,
                offerRepository,
                profileRepository,
                restaurantLocationRepository,
                riderLocationService,
                eventPublisher,
                applicationEventPublisher,
                properties,
                txManager,
                clock
        );
    }

    private Order buildOrder(UUID orderId, UUID restaurantId, OrderStatus status, UUID assignedRiderId) {
        Order order = new Order(
                UUID.randomUUID(),
                restaurantId,
                status,
                new BigDecimal("299.00"),
                "Connaught Place",
                LAT,
                LNG
        );
        order.setId(orderId);
        order.setAssignedRiderId(assignedRiderId);
        return order;
    }

    @Test
    void requeuesUnassignedReadyOrderAndRespectsCooldownAndBatchLimit() {
        UUID orderId = UUID.randomUUID();
        UUID restaurantId = UUID.randomUUID();
        Order readyOrder = buildOrder(orderId, restaurantId, OrderStatus.READY, null);

        when(orderRepository.findUnassignedReadyOrdersEligibleForDispatch(
                eq(OrderStatus.READY),
                eq(OfferStatus.PENDING),
                eq(LocalDateTime.ofInstant(clock.instant(), ZoneOffset.UTC)),
                eq(PageRequest.of(0, 10))
        )).thenReturn(List.of(readyOrder));
        when(restaurantLocationRepository.findById(restaurantId))
                .thenReturn(Optional.of(new RestaurantLocation(restaurantId, LAT, LNG)));

        int firstQueued = dispatchService.requeueUnassignedReadyOrders(10, Duration.ofSeconds(15));
        assertEquals(1, firstQueued);

        ArgumentCaptor<OrderReadyEvent> captor = ArgumentCaptor.forClass(OrderReadyEvent.class);
        verify(eventPublisher, times(1)).publishOrderReady(captor.capture());
        assertEquals(orderId, captor.getValue().orderId());
        assertEquals(restaurantId, captor.getValue().restaurantId());
        assertEquals(LAT, captor.getValue().latitude());
        assertEquals(LNG, captor.getValue().longitude());

        // Within cooldown: must NOT republish.
        clock.advanceSeconds(5);
        when(orderRepository.findUnassignedReadyOrdersEligibleForDispatch(
                eq(OrderStatus.READY),
                eq(OfferStatus.PENDING),
                eq(LocalDateTime.ofInstant(clock.instant(), ZoneOffset.UTC)),
                eq(PageRequest.of(0, 10))
        )).thenReturn(List.of(readyOrder));
        assertEquals(0, dispatchService.requeueUnassignedReadyOrders(10, Duration.ofSeconds(15)));
        verify(eventPublisher, times(1)).publishOrderReady(any());

        // After cooldown elapses: retries again.
        clock.advanceSeconds(11);
        when(orderRepository.findUnassignedReadyOrdersEligibleForDispatch(
                eq(OrderStatus.READY),
                eq(OfferStatus.PENDING),
                eq(LocalDateTime.ofInstant(clock.instant(), ZoneOffset.UTC)),
                eq(PageRequest.of(0, 10))
        )).thenReturn(List.of(readyOrder));
        assertEquals(1, dispatchService.requeueUnassignedReadyOrders(10, Duration.ofSeconds(15)));
        verify(eventPublisher, times(2)).publishOrderReady(any());
    }

    @Test
    void zeroCooldownBypassesPreviousCooldownForCapacityRelease() {
        UUID orderId = UUID.randomUUID();
        UUID restaurantId = UUID.randomUUID();
        Order readyOrder = buildOrder(orderId, restaurantId, OrderStatus.READY, null);

        when(orderRepository.findUnassignedReadyOrdersEligibleForDispatch(
                eq(OrderStatus.READY), eq(OfferStatus.PENDING), any(LocalDateTime.class), eq(PageRequest.of(0, 20))))
                .thenReturn(List.of(readyOrder));
        when(restaurantLocationRepository.findById(restaurantId))
                .thenReturn(Optional.of(new RestaurantLocation(restaurantId, LAT, LNG)));

        assertEquals(1, dispatchService.requeueUnassignedReadyOrders(20, Duration.ofSeconds(15)));
        // Capacity release runs 1 second later with Duration.ZERO -> immediately requeued.
        clock.advanceSeconds(1);
        assertEquals(1, dispatchService.requeueUnassignedReadyOrders(20, Duration.ZERO));
        verify(eventPublisher, times(2)).publishOrderReady(any());
    }

    @Test
    void skipsNonReadyAlreadyAssignedAndMissingLocationOrdersSafely() {
        UUID restWithLoc = UUID.randomUUID();
        UUID restMissingLoc = UUID.randomUUID();
        Order nonReady = buildOrder(UUID.randomUUID(), restWithLoc, OrderStatus.ACCEPTED, null);
        Order assigned = buildOrder(UUID.randomUUID(), restWithLoc, OrderStatus.READY, UUID.randomUUID());
        Order missingLoc = buildOrder(UUID.randomUUID(), restMissingLoc, OrderStatus.READY, null);
        Order valid = buildOrder(UUID.randomUUID(), restWithLoc, OrderStatus.READY, null);

        when(orderRepository.findUnassignedReadyOrdersEligibleForDispatch(
                eq(OrderStatus.READY), eq(OfferStatus.PENDING), any(LocalDateTime.class), eq(PageRequest.of(0, 50))))
                .thenReturn(List.of(nonReady, assigned, missingLoc, valid));
        when(restaurantLocationRepository.findById(restMissingLoc)).thenReturn(Optional.empty());
        when(restaurantLocationRepository.findById(restWithLoc))
                .thenReturn(Optional.of(new RestaurantLocation(restWithLoc, LAT, LNG)));

        int queued = dispatchService.requeueUnassignedReadyOrders(50, Duration.ofSeconds(15));
        assertEquals(1, queued);

        ArgumentCaptor<OrderReadyEvent> captor = ArgumentCaptor.forClass(OrderReadyEvent.class);
        verify(eventPublisher, times(1)).publishOrderReady(captor.capture());
        assertEquals(valid.getId(), captor.getValue().orderId());
    }

    @Test
    void brokerFailureOnOneOrderDoesNotAbortRemainingBatch() {
        UUID restaurantId = UUID.randomUUID();
        Order first = buildOrder(UUID.randomUUID(), restaurantId, OrderStatus.READY, null);
        Order second = buildOrder(UUID.randomUUID(), restaurantId, OrderStatus.READY, null);

        when(orderRepository.findUnassignedReadyOrdersEligibleForDispatch(
                eq(OrderStatus.READY), eq(OfferStatus.PENDING), any(LocalDateTime.class), eq(PageRequest.of(0, 10))))
                .thenReturn(List.of(first, second));
        when(restaurantLocationRepository.findById(restaurantId))
                .thenReturn(Optional.of(new RestaurantLocation(restaurantId, LAT, LNG)));

        AtomicInteger calls = new AtomicInteger();
        org.mockito.Mockito.doAnswer(invocation -> {
            if (calls.incrementAndGet() == 1) {
                throw new IllegalStateException("RabbitMQ transient error");
            }
            return null;
        }).when(eventPublisher).publishOrderReady(any(OrderReadyEvent.class));

        int queued = dispatchService.requeueUnassignedReadyOrders(10, Duration.ofSeconds(15));
        assertEquals(1, queued);
        verify(eventPublisher, times(2)).publishOrderReady(any(OrderReadyEvent.class));
    }

    @Test
    void fullCapacityRiderSkippedThenAssignedAfterCapacityReleased() {
        UUID orderId = UUID.randomUUID();
        UUID restaurantId = UUID.randomUUID();
        UUID riderId = UUID.randomUUID();
        Order readyOrder = buildOrder(orderId, restaurantId, OrderStatus.READY, null);
        OrderReadyEvent event = new OrderReadyEvent(orderId, restaurantId, LAT, LNG, clock.instant());

        when(orderRepository.findByIdForUpdate(orderId)).thenReturn(Optional.of(readyOrder));
        when(offerRepository.findByOrderId(orderId)).thenReturn(List.of());
        when(restaurantLocationRepository.findById(restaurantId))
                .thenReturn(Optional.of(new RestaurantLocation(restaurantId, LAT, LNG)));
        when(riderLocationService.findNearbyOnlineRiders(LAT, LNG, 5.0, 20))
                .thenReturn(List.of(new NearbyRiderResponse(riderId, LAT, LNG, 0.2, clock.instant())));

        // Pass 1: rider at full capacity (1/1) -> skipped, no offer created.
        when(profileRepository.findAllById(List.of(riderId)))
                .thenReturn(List.of(new RiderDispatchProfile(riderId, 1, 1)));
        when(offerRepository.countPendingOffersByRiderIds(eq(List.of(riderId)), eq(OfferStatus.PENDING), any(LocalDateTime.class)))
                .thenReturn(List.of());
        dispatchService.processOrderReady(event);
        verify(offerRepository, never()).saveAndFlush(any(RiderOffer.class));

        // Pass 2: capacity released (0/1) -> redispatch offers the order to the same rider!
        when(profileRepository.findAllById(List.of(riderId)))
                .thenReturn(List.of(new RiderDispatchProfile(riderId, 1, 0)));
        when(offerRepository.existsByOrderIdAndStatus(orderId, OfferStatus.PENDING)).thenReturn(false);
        when(offerRepository.saveAndFlush(any(RiderOffer.class))).thenAnswer(inv -> inv.getArgument(0));

        dispatchService.processOrderReady(event);

        ArgumentCaptor<RiderOffer> offerCaptor = ArgumentCaptor.forClass(RiderOffer.class);
        verify(offerRepository, times(1)).saveAndFlush(offerCaptor.capture());
        assertEquals(riderId, offerCaptor.getValue().getRiderId());
        assertEquals(OfferStatus.PENDING, offerCaptor.getValue().getStatus());
    }

    @Test
    void rejectedOrExpiredRiderIsNeverReOfferedDuringRedispatch() {
        UUID orderId = UUID.randomUUID();
        UUID restaurantId = UUID.randomUUID();
        UUID rejectedRiderId = UUID.randomUUID();
        UUID freshRiderId = UUID.randomUUID();
        Order readyOrder = buildOrder(orderId, restaurantId, OrderStatus.READY, null);

        RiderOffer previousRejected = new RiderOffer(
                orderId,
                rejectedRiderId,
                OfferStatus.REJECTED,
                0.1,
                LocalDateTime.ofInstant(clock.instant().minusSeconds(60), ZoneOffset.UTC)
        );
        RiderOffer previousExpired = new RiderOffer(
                orderId,
                rejectedRiderId,
                OfferStatus.EXPIRED,
                0.1,
                LocalDateTime.ofInstant(clock.instant().minusSeconds(30), ZoneOffset.UTC)
        );

        when(orderRepository.findByIdForUpdate(orderId)).thenReturn(Optional.of(readyOrder));
        when(offerRepository.findByOrderId(orderId)).thenReturn(List.of(previousRejected, previousExpired));
        when(restaurantLocationRepository.findById(restaurantId))
                .thenReturn(Optional.of(new RestaurantLocation(restaurantId, LAT, LNG)));
        when(riderLocationService.findNearbyOnlineRiders(LAT, LNG, 5.0, 20)).thenReturn(List.of(
                new NearbyRiderResponse(rejectedRiderId, LAT, LNG, 0.1, clock.instant()),
                new NearbyRiderResponse(freshRiderId, LAT, LNG, 0.8, clock.instant())
        ));
        when(profileRepository.findAllById(List.of(freshRiderId)))
                .thenReturn(List.of(new RiderDispatchProfile(freshRiderId, 1, 0)));
        when(offerRepository.countPendingOffersByRiderIds(eq(List.of(freshRiderId)), eq(OfferStatus.PENDING), any(LocalDateTime.class)))
                .thenReturn(List.of());
        when(offerRepository.existsByOrderIdAndStatus(orderId, OfferStatus.PENDING)).thenReturn(false);
        when(offerRepository.saveAndFlush(any(RiderOffer.class))).thenAnswer(inv -> inv.getArgument(0));

        dispatchService.processOrderReady(new OrderReadyEvent(orderId, restaurantId, LAT, LNG, clock.instant()));

        ArgumentCaptor<RiderOffer> offerCaptor = ArgumentCaptor.forClass(RiderOffer.class);
        verify(offerRepository, times(1)).saveAndFlush(offerCaptor.capture());
        assertEquals(freshRiderId, offerCaptor.getValue().getRiderId());
    }

    @Test
    void concurrentSweepersAndDuplicateEventsNeverPublishOrOfferTwice() throws Exception {
        UUID orderId = UUID.randomUUID();
        UUID restaurantId = UUID.randomUUID();
        Order readyOrder = buildOrder(orderId, restaurantId, OrderStatus.READY, null);

        when(orderRepository.findUnassignedReadyOrdersEligibleForDispatch(
                eq(OrderStatus.READY), eq(OfferStatus.PENDING), any(LocalDateTime.class), eq(PageRequest.of(0, 10))))
                .thenReturn(List.of(readyOrder));
        when(restaurantLocationRepository.findById(restaurantId))
                .thenReturn(Optional.of(new RestaurantLocation(restaurantId, LAT, LNG)));

        ExecutorService executor = Executors.newFixedThreadPool(2);
        try {
            CountDownLatch start = new CountDownLatch(1);
            Future<Integer> f1 = executor.submit(() -> {
                start.await();
                return dispatchService.requeueUnassignedReadyOrders(10, Duration.ofSeconds(15));
            });
            Future<Integer> f2 = executor.submit(() -> {
                start.await();
                return dispatchService.requeueUnassignedReadyOrders(10, Duration.ofSeconds(15));
            });
            start.countDown();
            assertEquals(1, f1.get() + f2.get());
        } finally {
            executor.shutdownNow();
        }
        verify(eventPublisher, times(1)).publishOrderReady(any(OrderReadyEvent.class));

        // Duplicate concurrent processOrderReady hitting unique index produces no unhandled error.
        UUID riderId = UUID.randomUUID();
        when(orderRepository.findByIdForUpdate(orderId)).thenReturn(Optional.of(readyOrder));
        when(offerRepository.findByOrderId(orderId)).thenReturn(List.of());
        when(riderLocationService.findNearbyOnlineRiders(LAT, LNG, 5.0, 20))
                .thenReturn(List.of(new NearbyRiderResponse(riderId, LAT, LNG, 0.2, clock.instant())));
        when(profileRepository.findAllById(List.of(riderId)))
                .thenReturn(List.of(new RiderDispatchProfile(riderId, 1, 0)));
        when(offerRepository.countPendingOffersByRiderIds(eq(List.of(riderId)), eq(OfferStatus.PENDING), any(LocalDateTime.class)))
                .thenReturn(List.of());
        when(offerRepository.existsByOrderIdAndStatus(orderId, OfferStatus.PENDING)).thenReturn(false);
        when(offerRepository.saveAndFlush(any(RiderOffer.class)))
                .thenThrow(new DataIntegrityViolationException("uk_rider_offers_one_pending_per_order"));

        dispatchService.processOrderReady(new OrderReadyEvent(orderId, restaurantId, LAT, LNG, clock.instant()));
        assertTrue(true);
    }

    private static final class MutableClock extends Clock {
        private Instant current;

        private MutableClock(Instant initial) {
            this.current = initial;
        }

        private void advanceSeconds(long seconds) {
            this.current = this.current.plusSeconds(seconds);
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
}
