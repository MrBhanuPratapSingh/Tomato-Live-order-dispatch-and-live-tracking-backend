package com.tomatolive.modules.tracking.service;

import com.tomatolive.modules.order.enums.OrderStatus;
import com.tomatolive.modules.rider.dto.RiderLocationSnapshot;
import com.tomatolive.modules.rider.service.RiderLocationService;
import com.tomatolive.modules.tracking.config.TrackingProperties;
import com.tomatolive.modules.tracking.dto.EtaInfoDto;
import com.tomatolive.modules.tracking.dto.LocationPointDto;
import com.tomatolive.modules.tracking.dto.OrderTrackingSnapshot;
import com.tomatolive.modules.tracking.dto.RiderCoordinateDto;
import com.tomatolive.modules.tracking.event.OrderRiderAssignedEvent;
import com.tomatolive.modules.tracking.event.OrderStatusChangedEvent;
import com.tomatolive.modules.tracking.event.RiderLocationUpdatedEvent;
import java.io.IOException;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArraySet;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

/**
 * In-process registry for active SSE order-tracking subscriptions.
 * Keeps lightweight order metadata in memory only while at least one client is subscribed,
 * eliminating database polling while guaranteeing idempotent cleanup on disconnect.
 */
@Component
public class OrderTrackingHub {

    public static final String EVENT_SNAPSHOT = "snapshot";
    public static final String EVENT_ORDER_STATUS = "order-status";
    public static final String EVENT_RIDER_ASSIGNED = "rider-assigned";
    public static final String EVENT_RIDER_LOCATION = "rider-location";
    public static final String EVENT_RIDER_OFFLINE = "rider-offline";
    private static final String HEARTBEAT_COMMENT = "keepalive";

    private static final Logger log = LoggerFactory.getLogger(OrderTrackingHub.class);

    private final TrackingProperties properties;
    private final EtaCalculator etaCalculator;
    private final RiderLocationService riderLocationService;
    private final Clock clock;

    private final ConcurrentHashMap<UUID, OrderTrackingState> statesByOrderId = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<UUID, Set<UUID>> orderIdsByRiderId = new ConcurrentHashMap<>();

    @Autowired
    public OrderTrackingHub(
            TrackingProperties properties,
            EtaCalculator etaCalculator,
            RiderLocationService riderLocationService
    ) {
        this(properties, etaCalculator, riderLocationService, Clock.systemUTC());
    }

    public OrderTrackingHub(
            TrackingProperties properties,
            EtaCalculator etaCalculator,
            RiderLocationService riderLocationService,
            Clock clock
    ) {
        this.properties = properties;
        this.etaCalculator = etaCalculator;
        this.riderLocationService = riderLocationService;
        this.clock = clock;
    }

    /**
     * Registers a new SSE subscriber for {@code initialSnapshot.orderId()}, immediately sends
     * the initial snapshot event, and closes immediately if the order is already terminal.
     */
    public SseEmitter register(OrderTrackingSnapshot initialSnapshot) {
        Objects.requireNonNull(initialSnapshot, "initialSnapshot must not be null");
        UUID orderId = Objects.requireNonNull(initialSnapshot.orderId(), "orderId must not be null");

        SseEmitter emitter = createEmitter(properties.getSseTimeoutMs());
        TrackingSubscription subscription = new TrackingSubscription(orderId, emitter);

        if (isTerminal(initialSnapshot.status())) {
            OrderTrackingSnapshot terminalSnapshot = withEmittedMeta(initialSnapshot, clock.instant(), 1L);
            sendEventSafely(subscription, EVENT_SNAPSHOT, terminalSnapshot);
            completeSafely(subscription);
            return emitter;
        }

        OrderTrackingSnapshot snapshotToSend;

        OrderTrackingSnapshot[] snapshotHolder = new OrderTrackingSnapshot[1];
        UUID[] riderToIndexHolder = new UUID[1];

        // Add the subscription inside ConcurrentHashMap.compute so a concurrent unregister
        // cannot remove the state from statesByOrderId before this subscription is attached.
        statesByOrderId.compute(orderId, (id, existing) -> {
            OrderTrackingState state = existing != null ? existing : new OrderTrackingState(initialSnapshot);
            synchronized (state) {
                updateFromSnapshotIfNewer(state, initialSnapshot);
                state.subscriptions.add(subscription);
                riderToIndexHolder[0] = state.assignedRiderId;
                snapshotHolder[0] = buildSnapshotLocked(state, clock.instant());
            }
            return state;
        });

        if (riderToIndexHolder[0] != null) {
            indexOrderForRider(riderToIndexHolder[0], orderId);
        }
        snapshotToSend = snapshotHolder[0];

        emitter.onCompletion(() -> unregister(orderId, subscription));
        emitter.onTimeout(() -> {
            unregister(orderId, subscription);
            completeSafely(subscription);
        });
        emitter.onError(ex -> {
            log.debug("SSE emitter error for orderId={}", orderId, ex);
            unregister(orderId, subscription);
            completeSafely(subscription);
        });

        boolean sent = sendEventSafely(subscription, EVENT_SNAPSHOT, snapshotToSend);
        if (!sent) {
            unregister(orderId, subscription);
            completeSafely(subscription);
        }

        return emitter;
    }

    /**
     * Updates cached status for an actively tracked order and pushes an {@code order-status} event.
     * Completes and removes subscriptions automatically when reaching a terminal status.
     */
    public void onOrderStatusChanged(OrderStatusChangedEvent event) {
        if (event == null || event.orderId() == null || event.status() == null) {
            return;
        }

        UUID orderId = event.orderId();
        OrderTrackingState state = statesByOrderId.get(orderId);
        if (state == null) {
            return;
        }

        OrderTrackingSnapshot snapshot;
        List<TrackingSubscription> targets;
        boolean terminal;
        UUID riderToUnindex = null;

        synchronized (state) {
            if (state.subscriptions.isEmpty()) {
                return;
            }
            if (isTerminal(state.status)) {
                return;
            }

            state.status = event.status();
            state.updatedAt = event.updatedAt() != null ? event.updatedAt() : clock.instant();
            terminal = isTerminal(state.status);
            if (terminal) {
                // Never expose stale coordinates after completion/cancellation.
                state.riderOnline = false;
                state.riderLocation = null;
                riderToUnindex = state.assignedRiderId;
            }
            snapshot = buildSnapshotLocked(state, clock.instant());
            targets = new ArrayList<>(state.subscriptions);
        }

        broadcast(orderId, targets, EVENT_ORDER_STATUS, snapshot);

        if (terminal) {
            for (TrackingSubscription subscription : targets) {
                unregister(orderId, subscription);
                completeSafely(subscription);
            }
            if (riderToUnindex != null) {
                unindexOrderForRider(riderToUnindex, orderId);
            }
        }
    }

    /**
     * Updates the assigned rider for an actively tracked order, fetches the rider's current online
     * coordinates from Redis once, and pushes a {@code rider-assigned} event.
     */
    public void onOrderRiderAssigned(OrderRiderAssignedEvent event) {
        if (event == null || event.orderId() == null || event.riderId() == null) {
            return;
        }

        UUID orderId = event.orderId();
        UUID riderId = event.riderId();
        OrderTrackingState state = statesByOrderId.get(orderId);
        if (state == null) {
            return;
        }

        Optional<RiderLocationSnapshot> liveLocation = riderLocationService.getRiderLocation(riderId);

        OrderTrackingSnapshot snapshot;
        List<TrackingSubscription> targets;
        UUID previousRiderId;

        synchronized (state) {
            if (state.subscriptions.isEmpty() || isTerminal(state.status)) {
                return;
            }

            previousRiderId = state.assignedRiderId;
            state.assignedRiderId = riderId;
            state.updatedAt = event.assignedAt() != null ? event.assignedAt() : clock.instant();

            if (liveLocation.isPresent()) {
                RiderLocationSnapshot live = liveLocation.get();
                state.riderOnline = true;
                state.riderLocation = new RiderCoordinateDto(live.latitude(), live.longitude(), live.lastUpdatedAt());
                state.lastRiderPingAt = live.lastUpdatedAt();
            } else {
                state.riderOnline = false;
                state.riderLocation = null;
                state.lastRiderPingAt = null;
            }

            snapshot = buildSnapshotLocked(state, clock.instant());
            targets = new ArrayList<>(state.subscriptions);
        }

        if (previousRiderId != null && !previousRiderId.equals(riderId)) {
            unindexOrderForRider(previousRiderId, orderId);
        }
        indexOrderForRider(riderId, orderId);

        broadcast(orderId, targets, EVENT_RIDER_ASSIGNED, snapshot);
    }

    /**
     * Pushes a {@code rider-location} event to every actively tracked order assigned to this rider,
     * ignoring stale or duplicate GPS timestamps.
     */
    public void onRiderLocationUpdated(RiderLocationUpdatedEvent event) {
        if (event == null || event.riderId() == null || event.lastUpdatedAt() == null) {
            return;
        }

        UUID riderId = event.riderId();
        Set<UUID> orderIds = orderIdsByRiderId.get(riderId);
        if (orderIds == null || orderIds.isEmpty()) {
            return;
        }

        for (UUID orderId : orderIds) {
            OrderTrackingState state = statesByOrderId.get(orderId);
            if (state == null) {
                unindexOrderForRider(riderId, orderId);
                continue;
            }

            OrderTrackingSnapshot snapshot;
            List<TrackingSubscription> targets;

            synchronized (state) {
                if (state.subscriptions.isEmpty() || isTerminal(state.status) || !riderId.equals(state.assignedRiderId)) {
                    continue;
                }
                if (state.status != OrderStatus.READY && state.status != OrderStatus.PICKED_UP) {
                    continue;
                }

                Instant incomingTs = event.lastUpdatedAt();
                if (state.lastRiderPingAt != null) {
                    if (incomingTs.isBefore(state.lastRiderPingAt)) {
                        continue;
                    }
                    if (incomingTs.equals(state.lastRiderPingAt) && state.riderOnline) {
                        continue;
                    }
                }

                state.riderOnline = true;
                state.riderLocation = new RiderCoordinateDto(event.latitude(), event.longitude(), incomingTs);
                state.lastRiderPingAt = incomingTs;
                state.updatedAt = incomingTs;

                snapshot = buildSnapshotLocked(state, clock.instant());
                targets = new ArrayList<>(state.subscriptions);
            }

            broadcast(orderId, targets, EVENT_RIDER_LOCATION, snapshot);
        }
    }

    /**
     * Sends an SSE comment heartbeat to all active subscriptions to detect dropped connections.
     */
    public void sendHeartbeats() {
        for (Map.Entry<UUID, OrderTrackingState> entry : statesByOrderId.entrySet()) {
            UUID orderId = entry.getKey();
            OrderTrackingState state = entry.getValue();
            List<TrackingSubscription> targets;
            synchronized (state) {
                if (state.subscriptions.isEmpty()) {
                    continue;
                }
                targets = new ArrayList<>(state.subscriptions);
            }

            for (TrackingSubscription subscription : targets) {
                if (!sendHeartbeatSafely(subscription)) {
                    unregister(orderId, subscription);
                    completeSafely(subscription);
                }
            }
        }
    }

    /**
     * Checks Redis presence only for riders currently assigned to active online tracking subscriptions.
     * Emits a single edge-triggered {@code rider-offline} event when a rider transitions online -> offline.
     */
    public void checkOfflineRiders() {
        List<OfflineCheckCandidate> candidates = new ArrayList<>();
        for (Map.Entry<UUID, OrderTrackingState> entry : statesByOrderId.entrySet()) {
            UUID orderId = entry.getKey();
            OrderTrackingState state = entry.getValue();
            synchronized (state) {
                if (state.subscriptions.isEmpty() || !isRiderTrackable(state.status)) {
                    continue;
                }
                if (state.assignedRiderId == null || !state.riderOnline) {
                    continue;
                }
                candidates.add(new OfflineCheckCandidate(orderId, state, state.assignedRiderId, state.lastRiderPingAt));
            }
        }

        if (candidates.isEmpty()) {
            return;
        }

        // Deduplicate Redis lookups when a single rider is assigned to multiple active tracked orders.
        Map<UUID, Boolean> onlineCache = new HashMap<>();
        for (OfflineCheckCandidate candidate : candidates) {
            boolean online = onlineCache.computeIfAbsent(
                    candidate.riderId(),
                    id -> riderLocationService.getRiderLocation(id).isPresent()
            );
            if (online) {
                continue;
            }

            OrderTrackingState state = candidate.state();
            OrderTrackingSnapshot snapshot;
            List<TrackingSubscription> targets;

            synchronized (state) {
                if (state.subscriptions.isEmpty()
                        || !isRiderTrackable(state.status)
                        || !state.riderOnline
                        || !candidate.riderId().equals(state.assignedRiderId)
                        || !Objects.equals(candidate.checkedLastPingAt(), state.lastRiderPingAt)) {
                    // Rider either went offline already, was reassigned, or sent a fresher ping during Redis read.
                    continue;
                }

                state.riderOnline = false;
                state.riderLocation = null;
                state.updatedAt = clock.instant();

                snapshot = buildSnapshotLocked(state, clock.instant());
                targets = new ArrayList<>(state.subscriptions);
            }

            broadcast(candidate.orderId(), targets, EVENT_RIDER_OFFLINE, snapshot);
        }
    }

    public int getActiveOrderCount() {
        return statesByOrderId.size();
    }

    public int getActiveSubscriptionCount() {
        int total = 0;
        for (OrderTrackingState state : statesByOrderId.values()) {
            total += state.subscriptions.size();
        }
        return total;
    }

    protected SseEmitter createEmitter(long timeoutMs) {
        return new SseEmitter(timeoutMs);
    }

    private void broadcast(
            UUID orderId,
            List<TrackingSubscription> targets,
            String eventName,
            OrderTrackingSnapshot snapshot
    ) {
        for (TrackingSubscription subscription : targets) {
            if (!sendEventSafely(subscription, eventName, snapshot)) {
                unregister(orderId, subscription);
                completeSafely(subscription);
            }
        }
    }

    private boolean sendEventSafely(TrackingSubscription subscription, String eventName, OrderTrackingSnapshot payload) {
        synchronized (subscription.sendLock) {
            if (subscription.closed) {
                return false;
            }
            try {
                subscription.emitter.send(
                        SseEmitter.event()
                                .id(String.valueOf(payload.sequence()))
                                .name(eventName)
                                .data(payload)
                );
                return true;
            } catch (IOException | RuntimeException ex) {
                log.debug("Failed to send SSE event '{}' for orderId={}: {}", eventName, subscription.orderId, ex.getMessage());
                subscription.closed = true;
                return false;
            }
        }
    }

    private boolean sendHeartbeatSafely(TrackingSubscription subscription) {
        synchronized (subscription.sendLock) {
            if (subscription.closed) {
                return false;
            }
            try {
                subscription.emitter.send(SseEmitter.event().comment(HEARTBEAT_COMMENT));
                return true;
            } catch (IOException | RuntimeException ex) {
                log.debug("Failed to send SSE heartbeat for orderId={}: {}", subscription.orderId, ex.getMessage());
                subscription.closed = true;
                return false;
            }
        }
    }

    private void completeSafely(TrackingSubscription subscription) {
        synchronized (subscription.sendLock) {
            if (subscription.completed) {
                return;
            }
            subscription.closed = true;
            subscription.completed = true;
            try {
                subscription.emitter.complete();
            } catch (RuntimeException ex) {
                log.debug("Ignoring SSE complete failure for orderId={}: {}", subscription.orderId, ex.getMessage());
            }
        }
    }

    private void unregister(UUID orderId, TrackingSubscription subscription) {
        synchronized (subscription.sendLock) {
            subscription.closed = true;
        }

        UUID[] riderToUnindex = new UUID[1];
        statesByOrderId.computeIfPresent(orderId, (id, state) -> {
            synchronized (state) {
                state.subscriptions.remove(subscription);
                if (state.subscriptions.isEmpty()) {
                    riderToUnindex[0] = state.assignedRiderId;
                    return null;
                }
                return state;
            }
        });

        if (riderToUnindex[0] != null) {
            unindexOrderForRiderIfUnused(riderToUnindex[0], orderId);
        }
    }

    private void indexOrderForRider(UUID riderId, UUID orderId) {
        orderIdsByRiderId.compute(riderId, (id, existing) -> {
            Set<UUID> orderIds = existing != null ? existing : new CopyOnWriteArraySet<>();
            orderIds.add(orderId);
            return orderIds;
        });
    }

    private void unindexOrderForRider(UUID riderId, UUID orderId) {
        orderIdsByRiderId.computeIfPresent(riderId, (id, orderIds) -> {
            orderIds.remove(orderId);
            return orderIds.isEmpty() ? null : orderIds;
        });
    }

    private void unindexOrderForRiderIfUnused(UUID riderId, UUID orderId) {
        orderIdsByRiderId.computeIfPresent(riderId, (id, orderIds) -> {
            OrderTrackingState current = statesByOrderId.get(orderId);
            if (current != null && riderId.equals(current.assignedRiderId)) {
                return orderIds;
            }
            orderIds.remove(orderId);
            return orderIds.isEmpty() ? null : orderIds;
        });
    }

    private void updateFromSnapshotIfNewer(OrderTrackingState state, OrderTrackingSnapshot incoming) {
        if (state.assignedRiderId == null && incoming.assignedRiderId() != null) {
            state.assignedRiderId = incoming.assignedRiderId();
        }
        if (state.restaurantLocation == null && incoming.restaurantLocation() != null) {
            state.restaurantLocation = incoming.restaurantLocation();
        }
        if (state.deliveryLocation == null && incoming.deliveryLocation() != null) {
            state.deliveryLocation = incoming.deliveryLocation();
        }
        if (incoming.riderOnline() && incoming.riderLocation() != null) {
            Instant incomingPing = incoming.riderLocation().lastUpdatedAt();
            if (state.lastRiderPingAt == null || (incomingPing != null && incomingPing.isAfter(state.lastRiderPingAt))) {
                state.riderOnline = true;
                state.riderLocation = incoming.riderLocation();
                state.lastRiderPingAt = incomingPing;
            }
        }
    }

    private OrderTrackingSnapshot buildSnapshotLocked(OrderTrackingState state, Instant emittedAt) {
        long seq = ++state.sequence;
        RiderCoordinateDto effectiveRiderLocation = state.riderOnline ? state.riderLocation : null;
        EtaInfoDto eta = etaCalculator.calculate(
                state.status,
                state.assignedRiderId,
                state.riderOnline,
                effectiveRiderLocation,
                state.restaurantLocation,
                state.deliveryLocation
        );
        return new OrderTrackingSnapshot(
                state.orderId,
                state.status,
                state.assignedRiderId,
                state.riderOnline,
                effectiveRiderLocation,
                state.restaurantLocation,
                state.deliveryLocation,
                eta,
                state.updatedAt,
                emittedAt,
                seq
        );
    }

    private OrderTrackingSnapshot withEmittedMeta(OrderTrackingSnapshot snapshot, Instant emittedAt, long sequence) {
        return new OrderTrackingSnapshot(
                snapshot.orderId(),
                snapshot.status(),
                snapshot.assignedRiderId(),
                snapshot.riderOnline(),
                snapshot.riderOnline() ? snapshot.riderLocation() : null,
                snapshot.restaurantLocation(),
                snapshot.deliveryLocation(),
                snapshot.eta(),
                snapshot.updatedAt(),
                emittedAt,
                sequence
        );
    }

    private boolean isTerminal(OrderStatus status) {
        return status == OrderStatus.DELIVERED || status == OrderStatus.CANCELLED;
    }

    private boolean isRiderTrackable(OrderStatus status) {
        return status == OrderStatus.READY || status == OrderStatus.PICKED_UP;
    }

    private static final class TrackingSubscription {
        private final UUID orderId;
        private final SseEmitter emitter;
        private final Object sendLock = new Object();
        private boolean closed;
        private boolean completed;

        private TrackingSubscription(UUID orderId, SseEmitter emitter) {
            this.orderId = orderId;
            this.emitter = emitter;
        }
    }

    private static final class OrderTrackingState {
        private final UUID orderId;
        private final Set<TrackingSubscription> subscriptions = new CopyOnWriteArraySet<>();
        private OrderStatus status;
        private UUID assignedRiderId;
        private boolean riderOnline;
        private RiderCoordinateDto riderLocation;
        private Instant lastRiderPingAt;
        private LocationPointDto restaurantLocation;
        private LocationPointDto deliveryLocation;
        private Instant updatedAt;
        private long sequence;

        private OrderTrackingState(OrderTrackingSnapshot initial) {
            this.orderId = initial.orderId();
            this.status = initial.status();
            this.assignedRiderId = initial.assignedRiderId();
            this.riderOnline = initial.riderOnline() && initial.riderLocation() != null;
            this.riderLocation = this.riderOnline ? initial.riderLocation() : null;
            this.lastRiderPingAt = this.riderOnline ? initial.riderLocation().lastUpdatedAt() : null;
            this.restaurantLocation = initial.restaurantLocation();
            this.deliveryLocation = initial.deliveryLocation();
            this.updatedAt = initial.updatedAt();
        }
    }

    private record OfflineCheckCandidate(
            UUID orderId,
            OrderTrackingState state,
            UUID riderId,
            Instant checkedLastPingAt
    ) {
    }
}
