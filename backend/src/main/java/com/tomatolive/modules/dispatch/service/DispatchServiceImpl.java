package com.tomatolive.modules.dispatch.service;

import com.tomatolive.modules.dispatch.config.DispatchProperties;
import com.tomatolive.modules.dispatch.dto.OfferActionResponse;
import com.tomatolive.modules.dispatch.dto.OfferSummaryDto;
import com.tomatolive.modules.dispatch.dto.RiderOffersResponse;
import com.tomatolive.modules.dispatch.entity.RiderDispatchProfile;
import com.tomatolive.modules.dispatch.entity.RiderOffer;
import com.tomatolive.modules.dispatch.enums.OfferStatus;
import com.tomatolive.modules.dispatch.event.OrderReadyEvent;
import com.tomatolive.modules.dispatch.exception.MissingRestaurantLocationException;
import com.tomatolive.modules.dispatch.exception.OfferExpiredException;
import com.tomatolive.modules.dispatch.exception.OfferNotFoundException;
import com.tomatolive.modules.dispatch.exception.OfferStateConflictException;
import com.tomatolive.modules.dispatch.exception.OrderAlreadyAssignedException;
import com.tomatolive.modules.dispatch.exception.RiderCapacityExceededException;
import com.tomatolive.modules.dispatch.messaging.OrderDispatchEventPublisher;
import com.tomatolive.modules.dispatch.repository.RiderDispatchProfileRepository;
import com.tomatolive.modules.dispatch.repository.RiderOfferRepository;
import com.tomatolive.modules.order.entity.Order;
import com.tomatolive.modules.order.enums.OrderStatus;
import com.tomatolive.modules.order.exception.OrderNotFoundException;
import com.tomatolive.modules.order.repository.OrderRepository;
import com.tomatolive.modules.restaurant.entity.RestaurantLocation;
import com.tomatolive.modules.restaurant.repository.RestaurantLocationRepository;
import com.tomatolive.modules.rider.dto.NearbyRiderResponse;
import com.tomatolive.modules.rider.service.RiderLocationService;
import com.tomatolive.modules.tracking.event.OrderRiderAssignedEvent;
import com.tomatolive.security.CustomUserDetails;
import jakarta.persistence.OptimisticLockException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.PageRequest;
import org.springframework.orm.ObjectOptimisticLockingFailureException;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * PostgreSQL-backed automatic rider dispatch service.
 * Uses pessimistic row locks on orders/offers, partial unique indexes, and atomic capacity
 * updates so double assignment and capacity overflow cannot occur under concurrency.
 */
@Service
public class DispatchServiceImpl implements DispatchService {

    private static final Logger log = LoggerFactory.getLogger(DispatchServiceImpl.class);
    private static final String ROLE_RIDER = "ROLE_RIDER";

    private final OrderRepository orderRepository;
    private final RiderOfferRepository offerRepository;
    private final RiderDispatchProfileRepository profileRepository;
    private final RestaurantLocationRepository restaurantLocationRepository;
    private final RiderLocationService riderLocationService;
    private final OrderDispatchEventPublisher eventPublisher;
    private final ApplicationEventPublisher applicationEventPublisher;
    private final DispatchProperties properties;
    private final TransactionTemplate writeTx;
    private final TransactionTemplate readNewTx;
    private final Clock clock;
    private final ConcurrentHashMap<UUID, Instant> lastRedispatchAttemptByOrder = new ConcurrentHashMap<>();

    @Autowired
    public DispatchServiceImpl(
            OrderRepository orderRepository,
            RiderOfferRepository offerRepository,
            RiderDispatchProfileRepository profileRepository,
            RestaurantLocationRepository restaurantLocationRepository,
            RiderLocationService riderLocationService,
            OrderDispatchEventPublisher eventPublisher,
            ApplicationEventPublisher applicationEventPublisher,
            DispatchProperties properties,
            PlatformTransactionManager transactionManager
    ) {
        this(
                orderRepository,
                offerRepository,
                profileRepository,
                restaurantLocationRepository,
                riderLocationService,
                eventPublisher,
                applicationEventPublisher,
                properties,
                transactionManager,
                Clock.systemUTC()
        );
    }

    public DispatchServiceImpl(
            OrderRepository orderRepository,
            RiderOfferRepository offerRepository,
            RiderDispatchProfileRepository profileRepository,
            RestaurantLocationRepository restaurantLocationRepository,
            RiderLocationService riderLocationService,
            OrderDispatchEventPublisher eventPublisher,
            ApplicationEventPublisher applicationEventPublisher,
            DispatchProperties properties,
            PlatformTransactionManager transactionManager,
            Clock clock
    ) {
        this.orderRepository = orderRepository;
        this.offerRepository = offerRepository;
        this.profileRepository = profileRepository;
        this.restaurantLocationRepository = restaurantLocationRepository;
        this.riderLocationService = riderLocationService;
        this.eventPublisher = eventPublisher;
        this.applicationEventPublisher = applicationEventPublisher;
        this.properties = properties;
        this.clock = clock;

        this.writeTx = new TransactionTemplate(transactionManager);
        this.writeTx.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRED);

        this.readNewTx = new TransactionTemplate(transactionManager);
        this.readNewTx.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        this.readNewTx.setReadOnly(true);
    }

    @Override
    public void processOrderReady(OrderReadyEvent event) {
        if (event == null || event.orderId() == null) {
            return;
        }

        UUID orderId = event.orderId();
        LocalDateTime now = nowLocalDateTime();

        DispatchPreparation prep = writeTx.execute(status -> {
            Optional<Order> orderOpt = orderRepository.findByIdForUpdate(orderId);
            if (orderOpt.isEmpty()) {
                log.warn("Skipping dispatch for missing orderId={}", orderId);
                return DispatchPreparation.skip();
            }

            Order order = orderOpt.get();
            if (order.getStatus() != OrderStatus.READY || order.getAssignedRiderId() != null) {
                log.info("Skipping dispatch for orderId={} (status={}, assigned={})",
                        orderId, order.getStatus(), order.getAssignedRiderId() != null);
                return DispatchPreparation.skip();
            }

            List<RiderOffer> existingOffers = offerRepository.findByOrderId(orderId);
            Set<UUID> excludedRiders = new HashSet<>();
            for (RiderOffer offer : existingOffers) {
                excludedRiders.add(offer.getRiderId());
                if (offer.getStatus() == OfferStatus.PENDING) {
                    if (!offer.getExpiresAt().isAfter(now)) {
                        offer.setStatus(OfferStatus.EXPIRED);
                        offer.setRespondedAt(now);
                        offerRepository.saveAndFlush(offer);
                        log.info("Expired stale pending offerId={} for orderId={}", offer.getId(), orderId);
                    } else {
                        // Idempotency: an active non-expired offer already exists for this order.
                        log.info("Active pending offerId={} already exists for orderId={}", offer.getId(), orderId);
                        return DispatchPreparation.skip();
                    }
                }
            }

            RestaurantLocation restaurantLocation = restaurantLocationRepository.findById(order.getRestaurantId())
                    .orElseThrow(() -> {
                        log.error(
                                "Cannot dispatch orderId={}: restaurantId={} has no configured pickup location. "
                                        + "Refusing to fall back to delivery coordinates; sending event for recovery.",
                                orderId,
                                order.getRestaurantId()
                        );
                        return new MissingRestaurantLocationException(order.getRestaurantId());
                    });

            return DispatchPreparation.search(
                    restaurantLocation.getLatitude(),
                    restaurantLocation.getLongitude(),
                    excludedRiders
            );
        });

        if (prep == null || !prep.shouldSearch()) {
            return;
        }

        List<NearbyRiderResponse> nearbyRiders = riderLocationService.findNearbyOnlineRiders(
                prep.latitude(),
                prep.longitude(),
                properties.getSearchRadiusKm(),
                properties.getMaxCandidates()
        );

        List<UUID> candidateIds = new ArrayList<>();
        for (NearbyRiderResponse candidate : nearbyRiders) {
            UUID candidateId = candidate.riderId();
            if (!prep.excludedRiderIds().contains(candidateId)) {
                candidateIds.add(candidateId);
            }
        }

        if (candidateIds.isEmpty()) {
            log.info("No eligible online rider with available capacity found for orderId={}", orderId);
            return;
        }

        // Batch-load rider profiles and grouped pending offer counts to avoid N+1 database queries.
        Map<UUID, RiderDispatchProfile> profilesById = new HashMap<>();
        for (RiderDispatchProfile profile : profileRepository.findAllById(candidateIds)) {
            if (profile != null && profile.getRiderId() != null) {
                profilesById.put(profile.getRiderId(), profile);
            }
        }

        Map<UUID, Long> pendingCountsByRiderId = new HashMap<>();
        for (RiderOfferRepository.RiderPendingOfferCount row :
                offerRepository.countPendingOffersByRiderIds(candidateIds, OfferStatus.PENDING, now)) {
            if (row != null && row.getRiderId() != null) {
                pendingCountsByRiderId.put(row.getRiderId(), row.getPendingCount());
            }
        }

        // findNearbyOnlineRiders() already verified 60s online presence via Redis MGET; no redundant per-rider GET.
        NearbyRiderResponse selectedCandidate = null;
        NearbyRiderResponse fallbackCandidate = null;
        for (NearbyRiderResponse candidate : nearbyRiders) {
            UUID candidateId = candidate.riderId();
            if (prep.excludedRiderIds().contains(candidateId)) {
                continue;
            }
            RiderDispatchProfile profile = profilesById.get(candidateId);
            if (profile == null) {
                profile = getOrCreateProfile(candidateId);
            }
            if (!profile.hasAvailableCapacity()) {
                continue;
            }
            if (fallbackCandidate == null) {
                fallbackCandidate = candidate;
            }
            // Prefer the nearest rider who still has unoffered capacity (active + pending < max)
            // to avoid piling concurrent burst offers onto a single closest rider.
            long activePendingOffers = pendingCountsByRiderId.getOrDefault(candidateId, 0L);
            if (profile.getActiveOrderCount() + activePendingOffers < profile.getMaxCapacity()) {
                selectedCandidate = candidate;
                break;
            }
        }
        if (selectedCandidate == null) {
            selectedCandidate = fallbackCandidate;
        }

        if (selectedCandidate == null) {
            log.info("No eligible online rider with available capacity found for orderId={}", orderId);
            return;
        }

        NearbyRiderResponse chosen = selectedCandidate;
        LocalDateTime offerNow = nowLocalDateTime();
        LocalDateTime expiresAt = offerNow.plusSeconds(properties.getOfferExpirySeconds());

        try {
            writeTx.execute(status -> {
                Optional<Order> orderOpt = orderRepository.findByIdForUpdate(orderId);
                if (orderOpt.isEmpty()) {
                    return null;
                }
                Order order = orderOpt.get();
                if (order.getStatus() != OrderStatus.READY || order.getAssignedRiderId() != null) {
                    return null;
                }
                if (offerRepository.existsByOrderIdAndStatus(orderId, OfferStatus.PENDING)) {
                    return null;
                }

                RiderOffer offer = new RiderOffer(
                        orderId,
                        chosen.riderId(),
                        OfferStatus.PENDING,
                        chosen.distanceKm(),
                        expiresAt
                );
                RiderOffer saved = offerRepository.saveAndFlush(offer);
                lastRedispatchAttemptByOrder.remove(orderId);
                log.info("Created pending offerId={} for orderId={} riderId={} distanceKm={} expiresAt={}",
                        saved.getId(), orderId, chosen.riderId(), chosen.distanceKm(), expiresAt);
                return saved;
            });
        } catch (DataIntegrityViolationException ex) {
            // Concurrent RabbitMQ redelivery hit partial unique index uk_rider_offers_one_pending_per_order or (order, rider).
            log.info("Duplicate dispatch offer suppressed for orderId={} riderId={}", orderId, chosen.riderId());
        }
    }

    @Override
    public RiderOffersResponse getPendingOffers(CustomUserDetails actor, UUID riderId) {
        validateRiderSelfAccess(actor, riderId);
        LocalDateTime now = nowLocalDateTime();

        List<OrderReadyEvent> fallbackEvents = new ArrayList<>();
        List<OfferSummaryDto> activeOffers = writeTx.execute(status -> {
            List<RiderOffer> pending = offerRepository.findByRiderIdAndStatusOrderByCreatedAtAsc(riderId, OfferStatus.PENDING);
            List<OfferSummaryDto> summaries = new ArrayList<>();

            for (RiderOffer offer : pending) {
                if (!offer.getExpiresAt().isAfter(now)) {
                    offer.setStatus(OfferStatus.EXPIRED);
                    offer.setRespondedAt(now);
                    offerRepository.saveAndFlush(offer);
                    buildFallbackEventIfDispatchable(offer.getOrderId()).ifPresent(fallbackEvents::add);
                } else {
                    summaries.add(new OfferSummaryDto(offer.getId(), offer.getOrderId()));
                }
            }
            return summaries;
        });

        publishFallbackEvents(fallbackEvents);
        return new RiderOffersResponse(activeOffers != null ? activeOffers : List.of());
    }

    @Override
    public OfferActionResponse acceptOffer(CustomUserDetails actor, UUID riderId, UUID offerId) {
        validateRiderSelfAccess(actor, riderId);
        if (offerId == null) {
            throw new IllegalArgumentException("Offer ID must not be null.");
        }

        LocalDateTime now = nowLocalDateTime();

        AcceptOutcome outcome;
        try {
            outcome = writeTx.execute(status -> {
                RiderOffer offer = offerRepository.findByIdForUpdate(offerId)
                        .orElseThrow(() -> new OfferNotFoundException(offerId));

                if (!offer.getRiderId().equals(riderId)) {
                    throw new AccessDeniedException("Riders can only respond to their own offers.");
                }
                if (offer.getStatus() != OfferStatus.PENDING) {
                    throw new OfferStateConflictException("Offer is no longer pending (status=" + offer.getStatus() + ").");
                }
                if (!offer.getExpiresAt().isAfter(now)) {
                    offer.setStatus(OfferStatus.EXPIRED);
                    offer.setRespondedAt(now);
                    offerRepository.saveAndFlush(offer);
                    OrderReadyEvent fallback = buildFallbackEventIfDispatchable(offer.getOrderId()).orElse(null);
                    return AcceptOutcome.expired(fallback);
                }

                Order order = orderRepository.findByIdForUpdate(offer.getOrderId())
                        .orElseThrow(() -> new OrderNotFoundException(offer.getOrderId()));

                if (order.getStatus() != OrderStatus.READY) {
                    throw new OfferStateConflictException("Order is not READY for pickup (status=" + order.getStatus() + ").");
                }
                if (order.getAssignedRiderId() != null) {
                    throw new OrderAlreadyAssignedException(order.getId());
                }

                // Ensure capacity profile exists before atomic conditional increment.
                getOrCreateProfileInCurrentTx(riderId);
                int reservedRows = profileRepository.tryIncrementActiveOrders(riderId, now);
                if (reservedRows == 0) {
                    throw new RiderCapacityExceededException(riderId);
                }

                offer.setStatus(OfferStatus.ACCEPTED);
                offer.setRespondedAt(now);
                offerRepository.saveAndFlush(offer);

                order.setAssignedRiderId(riderId);
                orderRepository.saveAndFlush(order);

                // Publish inside the transaction so @TransactionalEventListener(AFTER_COMMIT)
                // delivers only after the outermost database transaction commits.
                applicationEventPublisher.publishEvent(new OrderRiderAssignedEvent(
                        order.getId(),
                        riderId,
                        clock.instant()
                ));

                log.info("Accepted offerId={} assigning orderId={} to riderId={}", offerId, order.getId(), riderId);
                return AcceptOutcome.accepted(new OfferActionResponse(
                        offer.getId(),
                        order.getId(),
                        riderId,
                        OfferStatus.ACCEPTED,
                        now
                ));
            });
        } catch (DataIntegrityViolationException | ObjectOptimisticLockingFailureException | OptimisticLockException ex) {
            throw new OrderAlreadyAssignedException(offerId);
        }

        if (outcome != null && outcome.expired()) {
            if (outcome.fallbackEvent() != null) {
                publishFallbackSafely(outcome.fallbackEvent());
            }
            throw new OfferExpiredException(offerId);
        }

        return outcome.response();
    }

    @Override
    public OfferActionResponse rejectOffer(CustomUserDetails actor, UUID riderId, UUID offerId) {
        validateRiderSelfAccess(actor, riderId);
        if (offerId == null) {
            throw new IllegalArgumentException("Offer ID must not be null.");
        }

        LocalDateTime now = nowLocalDateTime();
        RejectOutcome outcome = writeTx.execute(status -> {
            RiderOffer offer = offerRepository.findByIdForUpdate(offerId)
                    .orElseThrow(() -> new OfferNotFoundException(offerId));

            if (!offer.getRiderId().equals(riderId)) {
                throw new AccessDeniedException("Riders can only respond to their own offers.");
            }
            if (offer.getStatus() != OfferStatus.PENDING) {
                throw new OfferStateConflictException("Offer is no longer pending (status=" + offer.getStatus() + ").");
            }

            OfferStatus newStatus = !offer.getExpiresAt().isAfter(now) ? OfferStatus.EXPIRED : OfferStatus.REJECTED;
            offer.setStatus(newStatus);
            offer.setRespondedAt(now);
            offerRepository.saveAndFlush(offer);

            OrderReadyEvent fallback = buildFallbackEventIfDispatchable(offer.getOrderId()).orElse(null);
            log.info("Rider riderId={} marked offerId={} as {} for orderId={}",
                    riderId, offerId, newStatus, offer.getOrderId());

            return new RejectOutcome(
                    new OfferActionResponse(offer.getId(), offer.getOrderId(), riderId, newStatus, now),
                    fallback
            );
        });

        if (outcome != null && outcome.fallbackEvent() != null) {
            publishFallbackSafely(outcome.fallbackEvent());
        }

        return outcome.response();
    }

    @Override
    public int expireOverdueOffers() {
        LocalDateTime now = nowLocalDateTime();
        List<RiderOffer> overdueOffers = offerRepository.findByStatusAndExpiresAtLessThanEqual(OfferStatus.PENDING, now);
        if (overdueOffers.isEmpty()) {
            return 0;
        }

        int expiredCount = 0;
        List<OrderReadyEvent> fallbackEvents = new ArrayList<>();

        for (RiderOffer candidate : overdueOffers) {
            OrderReadyEvent fallback = writeTx.execute(status -> {
                Optional<RiderOffer> lockedOpt = offerRepository.findByIdForUpdate(candidate.getId());
                if (lockedOpt.isEmpty()) {
                    return null;
                }
                RiderOffer locked = lockedOpt.get();
                if (locked.getStatus() != OfferStatus.PENDING || locked.getExpiresAt().isAfter(now)) {
                    return null;
                }
                locked.setStatus(OfferStatus.EXPIRED);
                locked.setRespondedAt(now);
                offerRepository.saveAndFlush(locked);
                log.info("Offer expiry sweep expired offerId={} for orderId={}", locked.getId(), locked.getOrderId());
                return buildFallbackEventIfDispatchable(locked.getOrderId()).orElse(null);
            });

            if (fallback != null) {
                expiredCount++;
                fallbackEvents.add(fallback);
            }
        }

        publishFallbackEvents(fallbackEvents);
        return expiredCount;
    }

    @Override
    public int requeueUnassignedReadyOrders(int limit, Duration cooldown) {
        if (limit <= 0) {
            throw new IllegalArgumentException("Redispatch batch limit must be greater than zero.");
        }
        Duration effectiveCooldown = cooldown == null || cooldown.isNegative() ? Duration.ZERO : cooldown;
        Instant now = clock.instant();
        LocalDateTime nowUtc = nowLocalDateTime();

        if (!effectiveCooldown.isZero()) {
            Instant pruneCutoff = now.minus(effectiveCooldown);
            lastRedispatchAttemptByOrder.entrySet().removeIf(entry -> !entry.getValue().isAfter(pruneCutoff));
        }

        List<Order> candidates = readNewTx.execute(status ->
                orderRepository.findUnassignedReadyOrdersEligibleForDispatch(
                        OrderStatus.READY,
                        OfferStatus.PENDING,
                        nowUtc,
                        PageRequest.of(0, limit)
                )
        );
        if (candidates == null || candidates.isEmpty()) {
            return 0;
        }

        int queuedCount = 0;
        for (Order order : candidates) {
            if (order == null
                    || order.getId() == null
                    || order.getStatus() != OrderStatus.READY
                    || order.getAssignedRiderId() != null) {
                continue;
            }

            UUID orderId = order.getId();
            boolean claimed = claimRedispatchAttempt(orderId, now, effectiveCooldown);
            if (!claimed) {
                continue;
            }

            Optional<RestaurantLocation> locationOpt =
                    restaurantLocationRepository.findById(order.getRestaurantId());
            if (locationOpt.isEmpty()) {
                log.warn("Skipping automatic redispatch for orderId={}: restaurantId={} has no pickup location",
                        orderId, order.getRestaurantId());
                continue;
            }

            RestaurantLocation location = locationOpt.get();
            OrderReadyEvent event = new OrderReadyEvent(
                    orderId,
                    order.getRestaurantId(),
                    location.getLatitude(),
                    location.getLongitude(),
                    now
            );
            try {
                eventPublisher.publishOrderReady(event);
                queuedCount++;
            } catch (RuntimeException ex) {
                log.error("Failed to publish automatic redispatch event for orderId={}", orderId, ex);
            }
        }

        if (queuedCount > 0) {
            log.info("Queued {} unassigned READY order(s) for automatic redispatch", queuedCount);
        }
        return queuedCount;
    }

    private boolean claimRedispatchAttempt(UUID orderId, Instant now, Duration cooldown) {
        if (cooldown.isZero()) {
            lastRedispatchAttemptByOrder.put(orderId, now);
            return true;
        }
        boolean[] allowed = new boolean[1];
        lastRedispatchAttemptByOrder.compute(orderId, (id, previous) -> {
            if (previous != null && previous.plus(cooldown).isAfter(now)) {
                allowed[0] = false;
                return previous;
            }
            allowed[0] = true;
            return now;
        });
        return allowed[0];
    }

    private RiderDispatchProfile getOrCreateProfile(UUID riderId) {
        Optional<RiderDispatchProfile> existing = profileRepository.findById(riderId);
        if (existing.isPresent()) {
            return existing.get();
        }
        try {
            return writeTx.execute(status -> getOrCreateProfileInCurrentTx(riderId));
        } catch (DataIntegrityViolationException ex) {
            return readNewTx.execute(status -> profileRepository.findById(riderId)
                    .orElseThrow(() -> ex));
        }
    }

    private RiderDispatchProfile getOrCreateProfileInCurrentTx(UUID riderId) {
        return profileRepository.findById(riderId)
                .orElseGet(() -> profileRepository.saveAndFlush(
                        new RiderDispatchProfile(riderId, properties.getDefaultRiderCapacity(), 0)
                ));
    }

    private Optional<OrderReadyEvent> buildFallbackEventIfDispatchable(UUID orderId) {
        return orderRepository.findById(orderId)
                .filter(order -> order.getStatus() == OrderStatus.READY && order.getAssignedRiderId() == null)
                .flatMap(order -> {
                    Optional<RestaurantLocation> locationOpt =
                            restaurantLocationRepository.findById(order.getRestaurantId());
                    if (locationOpt.isEmpty()) {
                        log.error(
                                "Cannot queue fallback dispatch for orderId={}: restaurantId={} has no configured pickup location. "
                                        + "Refusing to fall back to delivery coordinates.",
                                order.getId(),
                                order.getRestaurantId()
                        );
                        return Optional.empty();
                    }
                    RestaurantLocation location = locationOpt.get();
                    return Optional.of(new OrderReadyEvent(
                            order.getId(),
                            order.getRestaurantId(),
                            location.getLatitude(),
                            location.getLongitude(),
                            clock.instant()
                    ));
                });
    }

    private void publishFallbackEvents(List<OrderReadyEvent> events) {
        for (OrderReadyEvent event : events) {
            publishFallbackSafely(event);
        }
    }

    private void publishFallbackSafely(OrderReadyEvent event) {
        try {
            eventPublisher.publishOrderReady(event);
        } catch (RuntimeException ex) {
            log.error("Failed to publish fallback dispatch event for orderId={}", event.orderId(), ex);
        }
    }

    private void validateRiderSelfAccess(CustomUserDetails actor, UUID riderId) {
        if (actor == null || actor.getUserId() == null) {
            throw new AccessDeniedException("Authenticated rider principal is required.");
        }
        boolean isRider = actor.getAuthorities().stream()
                .anyMatch(authority -> ROLE_RIDER.equals(authority.getAuthority()));
        if (!isRider) {
            throw new AccessDeniedException("Only riders can access dispatch offers.");
        }
        if (riderId == null || !actor.getUserId().equals(riderId)) {
            throw new AccessDeniedException("Riders can only access their own offers.");
        }
    }

    private LocalDateTime nowLocalDateTime() {
        return LocalDateTime.ofInstant(clock.instant(), ZoneOffset.UTC);
    }

    private record DispatchPreparation(
            boolean shouldSearch,
            double latitude,
            double longitude,
            Set<UUID> excludedRiderIds
    ) {
        private static DispatchPreparation skip() {
            return new DispatchPreparation(false, 0.0, 0.0, Set.of());
        }

        private static DispatchPreparation search(double latitude, double longitude, Set<UUID> excludedRiderIds) {
            return new DispatchPreparation(true, latitude, longitude, excludedRiderIds);
        }
    }

    private record AcceptOutcome(boolean expired, OfferActionResponse response, OrderReadyEvent fallbackEvent) {
        private static AcceptOutcome accepted(OfferActionResponse response) {
            return new AcceptOutcome(false, response, null);
        }

        private static AcceptOutcome expired(OrderReadyEvent fallbackEvent) {
            return new AcceptOutcome(true, null, fallbackEvent);
        }
    }

    private record RejectOutcome(OfferActionResponse response, OrderReadyEvent fallbackEvent) {
    }
}
