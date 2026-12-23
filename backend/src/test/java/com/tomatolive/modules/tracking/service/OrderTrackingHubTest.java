package com.tomatolive.modules.tracking.service;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.when;

import com.tomatolive.modules.order.enums.OrderStatus;
import com.tomatolive.modules.rider.dto.RiderLocationSnapshot;
import com.tomatolive.modules.rider.service.RiderLocationService;
import com.tomatolive.modules.tracking.config.TrackingProperties;
import com.tomatolive.modules.tracking.dto.EtaInfoDto;
import com.tomatolive.modules.tracking.dto.LocationPointDto;
import com.tomatolive.modules.tracking.dto.OrderTrackingSnapshot;
import com.tomatolive.modules.tracking.dto.RiderCoordinateDto;
import com.tomatolive.modules.tracking.enums.EtaPhase;
import com.tomatolive.modules.tracking.event.OrderRiderAssignedEvent;
import com.tomatolive.modules.tracking.event.OrderStatusChangedEvent;
import com.tomatolive.modules.tracking.event.RiderLocationUpdatedEvent;
import java.io.IOException;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.Mockito;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.web.servlet.mvc.method.annotation.ResponseBodyEmitter;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

@ExtendWith(MockitoExtension.class)
class OrderTrackingHubTest {

    private static final Instant NOW = Instant.parse("2026-12-23T18:30:00Z");
    private static final LocationPointDto RESTAURANT = new LocationPointDto(28.6139, 77.2090);
    private static final LocationPointDto DELIVERY = new LocationPointDto(28.6319, 77.2090);

    @Mock
    private RiderLocationService riderLocationService;

    private List<RecordingEmitter> createdEmitters;
    private OrderTrackingHub hub;

    @BeforeEach
    void setUp() {
        createdEmitters = Collections.synchronizedList(new ArrayList<>());
        TrackingProperties properties = new TrackingProperties(1.3, 25.0, 2, 0.1, 1800000L, 15000L, 10000L);
        EtaCalculator etaCalculator = new EtaCalculator(properties);
        hub = new OrderTrackingHub(properties, etaCalculator, riderLocationService, Clock.fixed(NOW, ZoneOffset.UTC)) {
            @Override
            protected SseEmitter createEmitter(long timeoutMs) {
                RecordingEmitter emitter = new RecordingEmitter(timeoutMs);
                createdEmitters.add(emitter);
                return emitter;
            }
        };
    }

    @Test
    void registerSendsInitialSnapshotAndCleansUpOnCompletionTimeoutAndError() {
        UUID orderId = UUID.randomUUID();
        OrderTrackingSnapshot initial = snapshot(orderId, OrderStatus.READY, null, false, null, EtaPhase.AWAITING_RIDER);

        hub.register(initial);
        hub.register(initial);
        hub.register(initial);

        assertEquals(1, hub.getActiveOrderCount());
        assertEquals(3, hub.getActiveSubscriptionCount());
        for (RecordingEmitter emitter : createdEmitters) {
            assertEquals(1, emitter.sentEvents.size());
            assertTrue(emitter.sentEvents.get(0).contains("event:snapshot"));
        }

        createdEmitters.get(0).triggerCompletion();
        assertEquals(2, hub.getActiveSubscriptionCount());

        createdEmitters.get(1).triggerTimeout();
        assertEquals(1, hub.getActiveSubscriptionCount());
        assertTrue(createdEmitters.get(1).completed);

        createdEmitters.get(2).triggerError(new RuntimeException("connection reset"));
        assertEquals(0, hub.getActiveSubscriptionCount());
        assertEquals(0, hub.getActiveOrderCount());
        assertTrue(createdEmitters.get(2).completed);
    }

    @Test
    void registerForTerminalOrderSendsSnapshotCompletesImmediatelyAndRetainsNoState() {
        UUID orderId = UUID.randomUUID();
        OrderTrackingSnapshot delivered = snapshot(orderId, OrderStatus.DELIVERED, UUID.randomUUID(), false, null, EtaPhase.COMPLETED);

        hub.register(delivered);

        assertEquals(0, hub.getActiveOrderCount());
        assertEquals(0, hub.getActiveSubscriptionCount());
        assertEquals(1, createdEmitters.get(0).sentEvents.size());
        assertTrue(createdEmitters.get(0).sentEvents.get(0).contains("event:snapshot"));
        assertTrue(createdEmitters.get(0).completed);
    }

    @Test
    void statusChangeBroadcastsAndCompletesOnDelivered() {
        UUID orderId = UUID.randomUUID();
        UUID riderId = UUID.randomUUID();
        RiderCoordinateDto coords = new RiderCoordinateDto(28.6200, 77.2090, NOW);
        hub.register(snapshot(orderId, OrderStatus.READY, riderId, true, coords, EtaPhase.TO_PICKUP));

        hub.onOrderStatusChanged(new OrderStatusChangedEvent(orderId, OrderStatus.PICKED_UP, NOW.plusSeconds(5)));
        assertEquals(1, hub.getActiveOrderCount());
        RecordingEmitter emitter = createdEmitters.get(0);
        assertEquals(2, emitter.sentEvents.size());
        assertTrue(emitter.sentEvents.get(1).contains("event:order-status"));
        assertTrue(emitter.sentEvents.get(1).contains("TO_DESTINATION"));

        hub.onOrderStatusChanged(new OrderStatusChangedEvent(orderId, OrderStatus.DELIVERED, NOW.plusSeconds(10)));
        assertEquals(0, hub.getActiveOrderCount());
        assertEquals(0, hub.getActiveSubscriptionCount());
        assertTrue(emitter.completed);
        assertEquals(3, emitter.sentEvents.size());
        assertTrue(emitter.sentEvents.get(2).contains("COMPLETED"));
    }

    @Test
    void riderAssignedFetchesLiveCoordsAndSubscribesToLocationUpdates() {
        UUID orderId = UUID.randomUUID();
        UUID riderId = UUID.randomUUID();
        hub.register(snapshot(orderId, OrderStatus.READY, null, false, null, EtaPhase.AWAITING_RIDER));

        when(riderLocationService.getRiderLocation(riderId))
                .thenReturn(Optional.of(new RiderLocationSnapshot(riderId, 28.6100, 77.2090, NOW)));

        hub.onOrderRiderAssigned(new OrderRiderAssignedEvent(orderId, riderId, NOW));

        RecordingEmitter emitter = createdEmitters.get(0);
        assertEquals(2, emitter.sentEvents.size());
        assertTrue(emitter.sentEvents.get(1).contains("event:rider-assigned"));
        assertTrue(emitter.sentEvents.get(1).contains("TO_PICKUP"));

        hub.onRiderLocationUpdated(new RiderLocationUpdatedEvent(riderId, 28.6120, 77.2090, NOW.plusSeconds(5)));
        assertEquals(3, emitter.sentEvents.size());
        assertTrue(emitter.sentEvents.get(2).contains("event:rider-location"));
        assertTrue(emitter.sentEvents.get(2).contains("28.612"));
    }

    @Test
    void ignoresOutOfOrderAndDuplicateGpsTimestamps() {
        UUID orderId = UUID.randomUUID();
        UUID riderId = UUID.randomUUID();
        RiderCoordinateDto initialCoords = new RiderCoordinateDto(28.6200, 77.2090, NOW);
        hub.register(snapshot(orderId, OrderStatus.PICKED_UP, riderId, true, initialCoords, EtaPhase.TO_DESTINATION));

        RecordingEmitter emitter = createdEmitters.get(0);
        assertEquals(1, emitter.sentEvents.size());

        // Older timestamp -> ignored
        hub.onRiderLocationUpdated(new RiderLocationUpdatedEvent(riderId, 28.6000, 77.2090, NOW.minusSeconds(5)));
        // Exact duplicate while already online -> ignored
        hub.onRiderLocationUpdated(new RiderLocationUpdatedEvent(riderId, 28.6200, 77.2090, NOW));
        assertEquals(1, emitter.sentEvents.size());

        // Newer timestamp -> emitted
        hub.onRiderLocationUpdated(new RiderLocationUpdatedEvent(riderId, 28.6250, 77.2090, NOW.plusSeconds(5)));
        assertEquals(2, emitter.sentEvents.size());
        assertTrue(emitter.sentEvents.get(1).contains("28.625"));
    }

    @Test
    void offlineDetectionEmitsOnceSuppressesDuplicatesAndDeduplicatesRedisLookup() {
        UUID order1 = UUID.randomUUID();
        UUID order2 = UUID.randomUUID();
        UUID sharedRiderId = UUID.randomUUID();
        RiderCoordinateDto coords = new RiderCoordinateDto(28.6200, 77.2090, NOW);

        hub.register(snapshot(order1, OrderStatus.PICKED_UP, sharedRiderId, true, coords, EtaPhase.TO_DESTINATION));
        hub.register(snapshot(order2, OrderStatus.READY, sharedRiderId, true, coords, EtaPhase.TO_PICKUP));

        when(riderLocationService.getRiderLocation(sharedRiderId)).thenReturn(Optional.empty());

        hub.checkOfflineRiders();

        // Only one Redis lookup for both orders sharing the same rider.
        Mockito.verify(riderLocationService, Mockito.times(1)).getRiderLocation(sharedRiderId);
        for (RecordingEmitter emitter : createdEmitters) {
            assertEquals(2, emitter.sentEvents.size());
            assertTrue(emitter.sentEvents.get(1).contains("event:rider-offline"));
            assertTrue(emitter.sentEvents.get(1).contains("RIDER_OFFLINE"));
            assertTrue(emitter.sentEvents.get(1).contains("\"riderOnline\":false"));
            assertTrue(emitter.sentEvents.get(1).contains("\"riderLocation\":null"));
        }

        // Subsequent sweeps emit no duplicate offline events and do not query Redis again.
        hub.checkOfflineRiders();
        Mockito.verify(riderLocationService, Mockito.times(1)).getRiderLocation(sharedRiderId);
        assertEquals(2, createdEmitters.get(0).sentEvents.size());

        // Rider comes back online -> emits rider-location again.
        hub.onRiderLocationUpdated(new RiderLocationUpdatedEvent(sharedRiderId, 28.6220, 77.2090, NOW.plusSeconds(70)));
        assertEquals(3, createdEmitters.get(0).sentEvents.size());
        assertTrue(createdEmitters.get(0).sentEvents.get(2).contains("event:rider-location"));
        assertTrue(createdEmitters.get(0).sentEvents.get(2).contains("\"riderOnline\":true"));
    }

    @Test
    void failedSendRemovesDeadSubscriptionWithoutThrowing() {
        UUID orderId = UUID.randomUUID();
        UUID riderId = UUID.randomUUID();
        RiderCoordinateDto coords = new RiderCoordinateDto(28.6200, 77.2090, NOW);
        hub.register(snapshot(orderId, OrderStatus.PICKED_UP, riderId, true, coords, EtaPhase.TO_DESTINATION));

        RecordingEmitter emitter = createdEmitters.get(0);
        emitter.failNextSend = true;

        assertDoesNotThrow(() -> hub.onRiderLocationUpdated(
                new RiderLocationUpdatedEvent(riderId, 28.6250, 77.2090, NOW.plusSeconds(5))
        ));

        assertEquals(0, hub.getActiveSubscriptionCount());
        assertEquals(0, hub.getActiveOrderCount());
        assertTrue(emitter.completed);
    }

    @Test
    void heartbeatSendsKeepaliveAndRemovesDeadEmitters() {
        UUID orderId = UUID.randomUUID();
        hub.register(snapshot(orderId, OrderStatus.READY, null, false, null, EtaPhase.AWAITING_RIDER));
        hub.register(snapshot(orderId, OrderStatus.READY, null, false, null, EtaPhase.AWAITING_RIDER));

        createdEmitters.get(0).failNextSend = true;

        hub.sendHeartbeats();

        assertEquals(1, hub.getActiveSubscriptionCount());
        assertTrue(createdEmitters.get(0).completed);
        assertFalse(createdEmitters.get(1).completed);
        assertTrue(createdEmitters.get(1).sentEvents.get(1).contains(":keepalive"));
    }

    @Test
    void concurrentUpdatesAndHeartbeatsRemainThreadSafe() throws Exception {
        UUID orderId = UUID.randomUUID();
        UUID riderId = UUID.randomUUID();
        RiderCoordinateDto coords = new RiderCoordinateDto(28.6139, 77.2090, NOW);
        hub.register(snapshot(orderId, OrderStatus.PICKED_UP, riderId, true, coords, EtaPhase.TO_DESTINATION));

        ExecutorService pool = Executors.newFixedThreadPool(4);
        CountDownLatch start = new CountDownLatch(1);
        AtomicInteger counter = new AtomicInteger(1);
        List<Future<?>> futures = new ArrayList<>();

        try {
            for (int t = 0; t < 2; t++) {
                futures.add(pool.submit(() -> {
                    start.await();
                    for (int i = 0; i < 25; i++) {
                        int step = counter.getAndIncrement();
                        hub.onRiderLocationUpdated(new RiderLocationUpdatedEvent(
                                riderId, 28.6139 + step * 0.0001, 77.2090, NOW.plusSeconds(step)
                        ));
                    }
                    return null;
                }));
            }
            futures.add(pool.submit(() -> {
                start.await();
                for (int i = 0; i < 25; i++) {
                    hub.sendHeartbeats();
                }
                return null;
            }));

            start.countDown();
            for (Future<?> f : futures) {
                f.get();
            }

            assertEquals(1, hub.getActiveSubscriptionCount());
            assertNotNull(createdEmitters.get(0));
            createdEmitters.get(0).triggerCompletion();
            assertEquals(0, hub.getActiveOrderCount());
            assertEquals(0, hub.getActiveSubscriptionCount());
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void concurrentRegisterAndUnregisterNeverOrphansSubscriptionOrRiderIndex() throws Exception {
        UUID orderId = UUID.randomUUID();
        UUID riderId = UUID.randomUUID();
        RiderCoordinateDto coords = new RiderCoordinateDto(28.6200, 77.2090, NOW);
        OrderTrackingSnapshot initial = snapshot(orderId, OrderStatus.PICKED_UP, riderId, true, coords, EtaPhase.TO_DESTINATION);

        ExecutorService pool = Executors.newFixedThreadPool(4);
        CountDownLatch start = new CountDownLatch(1);
        List<Future<?>> futures = new ArrayList<>();
        try {
            for (int t = 0; t < 4; t++) {
                futures.add(pool.submit(() -> {
                    start.await();
                    for (int i = 0; i < 25; i++) {
                        RecordingEmitter emitter = (RecordingEmitter) hub.register(initial);
                        emitter.triggerCompletion();
                    }
                    return null;
                }));
            }
            start.countDown();
            for (Future<?> f : futures) {
                f.get();
            }

            assertEquals(0, hub.getActiveOrderCount());
            assertEquals(0, hub.getActiveSubscriptionCount());

            // Fresh registration after rapid churn still receives rider location updates (not orphaned).
            RecordingEmitter finalEmitter = (RecordingEmitter) hub.register(initial);
            hub.onRiderLocationUpdated(new RiderLocationUpdatedEvent(riderId, 28.6250, 77.2090, NOW.plusSeconds(10)));
            assertEquals(2, finalEmitter.sentEvents.size());
            assertTrue(finalEmitter.sentEvents.get(1).contains("event:rider-location"));
            finalEmitter.triggerCompletion();
            assertEquals(0, hub.getActiveOrderCount());
        } finally {
            pool.shutdownNow();
        }
    }

    private OrderTrackingSnapshot snapshot(
            UUID orderId,
            OrderStatus status,
            UUID riderId,
            boolean riderOnline,
            RiderCoordinateDto riderLocation,
            EtaPhase phase
    ) {
        return new OrderTrackingSnapshot(
                orderId,
                status,
                riderId,
                riderOnline,
                riderLocation,
                RESTAURANT,
                DELIVERY,
                new EtaInfoDto(phase == EtaPhase.COMPLETED ? 0 : null, null, phase, null),
                NOW,
                NOW,
                0L
        );
    }

    private static final class RecordingEmitter extends SseEmitter {
        final List<String> sentEvents = new CopyOnWriteArrayList<>();
        volatile boolean failNextSend;
        volatile boolean completed;
        private Runnable completionCallback;
        private Runnable timeoutCallback;
        private java.util.function.Consumer<Throwable> errorCallback;

        RecordingEmitter(Long timeout) {
            super(timeout);
        }

        @Override
        public void send(SseEventBuilder builder) throws IOException {
            if (failNextSend) {
                failNextSend = false;
                throw new IOException("Broken pipe");
            }
            Set<ResponseBodyEmitter.DataWithMediaType> parts = builder.build();
            StringBuilder sb = new StringBuilder();
            for (ResponseBodyEmitter.DataWithMediaType part : parts) {
                Object data = part.getData();
                if (data instanceof OrderTrackingSnapshot s) {
                    sb.append("{\"riderOnline\":").append(s.riderOnline())
                            .append(",\"riderLocation\":")
                            .append(s.riderLocation() == null ? "null" : s.riderLocation().latitude())
                            .append(",\"etaPhase\":\"").append(s.eta().etaPhase()).append("\"}");
                } else {
                    sb.append(data);
                }
            }
            sentEvents.add(sb.toString());
        }

        @Override
        public void complete() {
            completed = true;
            if (completionCallback != null) {
                completionCallback.run();
            }
        }

        @Override
        public synchronized void onCompletion(Runnable callback) {
            this.completionCallback = callback;
        }

        @Override
        public synchronized void onTimeout(Runnable callback) {
            this.timeoutCallback = callback;
        }

        @Override
        public synchronized void onError(java.util.function.Consumer<Throwable> callback) {
            this.errorCallback = callback;
        }

        void triggerCompletion() {
            if (completionCallback != null) {
                completionCallback.run();
            }
        }

        void triggerTimeout() {
            if (timeoutCallback != null) {
                timeoutCallback.run();
            }
        }

        void triggerError(Throwable ex) {
            if (errorCallback != null) {
                errorCallback.accept(ex);
            }
        }
    }
}
