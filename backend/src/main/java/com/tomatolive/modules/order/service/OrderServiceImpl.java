package com.tomatolive.modules.order.service;

import com.tomatolive.modules.auth.entity.AppUser;
import com.tomatolive.modules.auth.entity.UserRole;
import com.tomatolive.modules.auth.repository.AppUserRepository;
import com.tomatolive.modules.dispatch.event.OrderReadyEvent;
import com.tomatolive.modules.dispatch.exception.MissingRestaurantLocationException;
import com.tomatolive.modules.dispatch.exception.OrderAlreadyAssignedException;
import com.tomatolive.modules.dispatch.messaging.OrderDispatchEventPublisher;
import com.tomatolive.modules.dispatch.repository.RiderDispatchProfileRepository;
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
import jakarta.persistence.OptimisticLockException;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.HexFormat;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.orm.ObjectOptimisticLockingFailureException;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Implements idempotent order creation backed by PostgreSQL unique constraints.
 */
@Service
public class OrderServiceImpl implements OrderService {

    private static final Logger log = LoggerFactory.getLogger(OrderServiceImpl.class);
    private static final String ROLE_CUSTOMER = "ROLE_CUSTOMER";
    private static final String ROLE_RESTAURANT = "ROLE_RESTAURANT";
    private static final String ROLE_RIDER = "ROLE_RIDER";
    private static final String ROLE_ADMIN = "ROLE_ADMIN";
    private static final int MAX_IDEMPOTENCY_KEY_LENGTH = 128;

    private static final Map<OrderStatus, OrderStatus> ALLOWED_TRANSITIONS = buildAllowedTransitions();
    private static final Set<OrderStatus> RESTAURANT_TARGET_STATUSES =
            EnumSet.of(OrderStatus.ACCEPTED, OrderStatus.READY);
    private static final Set<OrderStatus> RIDER_TARGET_STATUSES =
            EnumSet.of(OrderStatus.PICKED_UP, OrderStatus.DELIVERED);

    private static Map<OrderStatus, OrderStatus> buildAllowedTransitions() {
        Map<OrderStatus, OrderStatus> transitions = new EnumMap<>(OrderStatus.class);
        transitions.put(OrderStatus.PLACED, OrderStatus.ACCEPTED);
        transitions.put(OrderStatus.ACCEPTED, OrderStatus.READY);
        transitions.put(OrderStatus.READY, OrderStatus.PICKED_UP);
        transitions.put(OrderStatus.PICKED_UP, OrderStatus.DELIVERED);
        return Map.copyOf(transitions);
    }

    private final OrderRepository orderRepository;
    private final OrderIdempotencyKeyRepository idempotencyKeyRepository;
    private final AppUserRepository appUserRepository;
    private final OrderDispatchEventPublisher dispatchEventPublisher;
    private final ApplicationEventPublisher applicationEventPublisher;
    private final RiderDispatchProfileRepository riderDispatchProfileRepository;
    private final RestaurantLocationRepository restaurantLocationRepository;
    private final TransactionTemplate writeTransactionTemplate;
    private final TransactionTemplate readNewTransactionTemplate;

    public OrderServiceImpl(
            OrderRepository orderRepository,
            OrderIdempotencyKeyRepository idempotencyKeyRepository,
            AppUserRepository appUserRepository,
            OrderDispatchEventPublisher dispatchEventPublisher,
            ApplicationEventPublisher applicationEventPublisher,
            RiderDispatchProfileRepository riderDispatchProfileRepository,
            RestaurantLocationRepository restaurantLocationRepository,
            PlatformTransactionManager transactionManager
    ) {
        this.orderRepository = orderRepository;
        this.idempotencyKeyRepository = idempotencyKeyRepository;
        this.appUserRepository = appUserRepository;
        this.dispatchEventPublisher = dispatchEventPublisher;
        this.applicationEventPublisher = applicationEventPublisher;
        this.riderDispatchProfileRepository = riderDispatchProfileRepository;
        this.restaurantLocationRepository = restaurantLocationRepository;

        this.writeTransactionTemplate = new TransactionTemplate(transactionManager);
        this.writeTransactionTemplate.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRED);

        this.readNewTransactionTemplate = new TransactionTemplate(transactionManager);
        this.readNewTransactionTemplate.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        this.readNewTransactionTemplate.setReadOnly(true);
    }

    @Override
    public OrderResponse createOrder(
            CustomUserDetails customer,
            CreateOrderRequest request,
            String idempotencyKey
    ) {
        validateCustomerPrincipal(customer);
        if (request == null) {
            throw new IllegalArgumentException("Order request must not be null.");
        }

        UUID customerId = customer.getUserId();
        String normalizedKey = normalizeAndValidateIdempotencyKey(idempotencyKey);
        String normalizedAddress = request.getDeliveryAddress().trim();
        String requestHash = hashRequest(request, normalizedAddress);

        Optional<OrderResponse> existing = findExistingResponse(customerId, normalizedKey, requestHash);
        if (existing.isPresent()) {
            return existing.get();
        }

        AppUser restaurant = appUserRepository.findById(request.getRestaurantId())
                .orElseThrow(() -> new RestaurantNotFoundException(request.getRestaurantId()));
        if (restaurant.getRole() != UserRole.RESTAURANT) {
            throw new InvalidRestaurantException(request.getRestaurantId());
        }

        try {
            return writeTransactionTemplate.execute(status -> {
                Order order = new Order(
                        customerId,
                        restaurant.getId(),
                        OrderStatus.PLACED,
                        request.getTotalAmount(),
                        normalizedAddress,
                        request.getDeliveryLatitude(),
                        request.getDeliveryLongitude()
                );
                Order savedOrder = orderRepository.saveAndFlush(order);

                OrderIdempotencyKey keyRecord = new OrderIdempotencyKey(
                        customerId,
                        normalizedKey,
                        requestHash,
                        savedOrder.getId()
                );
                idempotencyKeyRepository.saveAndFlush(keyRecord);

                return OrderResponse.from(savedOrder);
            });
        } catch (DataIntegrityViolationException ex) {
            // Re-read in a fresh transaction because PostgreSQL aborts the losing transaction on constraint failure.
            return readNewTransactionTemplate.execute(status ->
                    findExistingResponse(customerId, normalizedKey, requestHash)
                            .orElseThrow(() -> ex)
            );
        }
    }

    @Override
    @Transactional(readOnly = true)
    public OrderResponse getOrderById(CustomUserDetails actor, UUID orderId) {
        if (actor == null || actor.getUserId() == null) {
            throw new AccessDeniedException("Authenticated principal is required.");
        }
        if (orderId == null) {
            throw new IllegalArgumentException("Order ID must not be null.");
        }

        Order order = orderRepository.findById(orderId)
                .orElseThrow(() -> new OrderNotFoundException(orderId));

        UUID actorId = actor.getUserId();
        boolean authorized = hasRole(actor, ROLE_ADMIN)
                || (hasRole(actor, ROLE_CUSTOMER) && actorId.equals(order.getCustomerId()))
                || (hasRole(actor, ROLE_RESTAURANT) && actorId.equals(order.getRestaurantId()))
                || (hasRole(actor, ROLE_RIDER) && actorId.equals(order.getAssignedRiderId()));

        if (!authorized) {
            throw new AccessDeniedException("You do not have permission to view this order.");
        }

        return OrderResponse.from(order);
    }

    @Override
    public OrderResponse updateOrderStatus(
            CustomUserDetails actor,
            UUID orderId,
            UpdateOrderStatusRequest request
    ) {
        if (actor == null || actor.getUserId() == null) {
            throw new AccessDeniedException("Authenticated principal is required.");
        }
        if (orderId == null) {
            throw new IllegalArgumentException("Order ID must not be null.");
        }
        if (request == null || request.getStatus() == null) {
            throw new IllegalArgumentException("Target status must not be null.");
        }

        boolean isRestaurant = hasRole(actor, ROLE_RESTAURANT);
        boolean isRider = hasRole(actor, ROLE_RIDER);

        // Least-privilege policy: CUSTOMER and ADMIN cannot update order status through this endpoint.
        if (!isRestaurant && !isRider) {
            throw new AccessDeniedException("Only assigned riders or owning restaurants can update order status.");
        }

        OrderStatus targetStatus = request.getStatus();
        OrderResponse response;

        try {
            response = writeTransactionTemplate.execute(txStatus -> {
                Order order = orderRepository.findById(orderId)
                        .orElseThrow(() -> new OrderNotFoundException(orderId));

                if (isRestaurant) {
                    if (!order.getRestaurantId().equals(actor.getUserId())) {
                        throw new AccessDeniedException("Restaurants can only update their own orders.");
                    }
                } else {
                    if (order.getAssignedRiderId() == null || !order.getAssignedRiderId().equals(actor.getUserId())) {
                        throw new AccessDeniedException("Order is not assigned to this rider.");
                    }
                }

                OrderStatus currentStatus = order.getStatus();
                if (currentStatus == OrderStatus.DELIVERED || currentStatus == OrderStatus.CANCELLED) {
                    throw new InvalidOrderStatusTransitionException(currentStatus, targetStatus);
                }

                OrderStatus expectedNext = ALLOWED_TRANSITIONS.get(currentStatus);
                if (expectedNext == null || expectedNext != targetStatus) {
                    throw new InvalidOrderStatusTransitionException(currentStatus, targetStatus);
                }

                if (isRestaurant) {
                    if (RIDER_TARGET_STATUSES.contains(targetStatus)) {
                        throw new AccessDeniedException("Only an assigned rider can transition an order to '" + targetStatus + "'.");
                    }
                    if (!RESTAURANT_TARGET_STATUSES.contains(targetStatus)) {
                        throw new InvalidOrderStatusTransitionException(currentStatus, targetStatus);
                    }
                } else {
                    if (RESTAURANT_TARGET_STATUSES.contains(targetStatus)) {
                        throw new AccessDeniedException("Only the owning restaurant can transition an order to '" + targetStatus + "'.");
                    }
                    if (!RIDER_TARGET_STATUSES.contains(targetStatus)) {
                        throw new InvalidOrderStatusTransitionException(currentStatus, targetStatus);
                    }
                }

                if (currentStatus == OrderStatus.PLACED
                        && targetStatus == OrderStatus.ACCEPTED
                        && order.getPaymentStatus() != PaymentStatus.PAID) {
                    throw new InvalidOrderStatusTransitionException(
                            "Order cannot be accepted before payment is confirmed (payment status: '"
                                    + order.getPaymentStatus() + "')."
                    );
                }

                order.setStatus(targetStatus);
                Order updatedOrder = orderRepository.saveAndFlush(order);

                if (targetStatus == OrderStatus.DELIVERED && updatedOrder.getAssignedRiderId() != null) {
                    riderDispatchProfileRepository.tryDecrementActiveOrders(
                            updatedOrder.getAssignedRiderId(),
                            LocalDateTime.now()
                    );
                }

                // Publish inside the transaction so @TransactionalEventListener(AFTER_COMMIT)
                // delivers only after the outermost database transaction commits.
                applicationEventPublisher.publishEvent(new OrderStatusChangedEvent(
                        updatedOrder.getId(),
                        updatedOrder.getStatus(),
                        Instant.now()
                ));

                return OrderResponse.from(updatedOrder);
            });
        } catch (ObjectOptimisticLockingFailureException | OptimisticLockException ex) {
            throw new OrderConflictException(ex);
        }

        if (response != null && targetStatus == OrderStatus.READY) {
            Optional<RestaurantLocation> locationOpt = restaurantLocationRepository.findById(response.getRestaurantId());
            if (locationOpt.isEmpty()) {
                log.error(
                        "Order {} transitioned to READY, but restaurant {} has no configured pickup location. "
                                + "Dispatch event was NOT published using delivery coordinates; configure restaurant location to recover.",
                        response.getOrderId(),
                        response.getRestaurantId()
                );
            } else {
                RestaurantLocation location = locationOpt.get();
                OrderReadyEvent event = new OrderReadyEvent(
                        response.getOrderId(),
                        response.getRestaurantId(),
                        location.getLatitude(),
                        location.getLongitude(),
                        Instant.now()
                );
                try {
                    dispatchEventPublisher.publishOrderReady(event);
                } catch (RuntimeException ex) {
                    log.error("Order {} transitioned to READY, but failed to publish dispatch event", response.getOrderId(), ex);
                }
            }
        }

        return response;
    }

    @Override
    @Transactional(readOnly = true)
    public RedispatchResponse retryDispatch(CustomUserDetails actor, UUID orderId) {
        if (actor == null || actor.getUserId() == null) {
            throw new AccessDeniedException("Authenticated principal is required.");
        }
        boolean isRestaurant = hasRole(actor, ROLE_RESTAURANT);
        boolean isAdmin = hasRole(actor, ROLE_ADMIN);
        if (!isRestaurant && !isAdmin) {
            throw new AccessDeniedException("Only the owning restaurant or an admin can retry dispatch.");
        }
        if (orderId == null) {
            throw new IllegalArgumentException("Order ID must not be null.");
        }

        Order order = orderRepository.findById(orderId)
                .orElseThrow(() -> new OrderNotFoundException(orderId));

        if (!isAdmin && !order.getRestaurantId().equals(actor.getUserId())) {
            throw new AccessDeniedException("Restaurants can only retry dispatch for their own orders.");
        }
        if (order.getStatus() != OrderStatus.READY) {
            throw new InvalidOrderStatusTransitionException(
                    "Dispatch retry is only allowed for orders in READY status (current status: '"
                            + order.getStatus() + "')."
            );
        }
        if (order.getAssignedRiderId() != null) {
            throw new OrderAlreadyAssignedException(orderId);
        }

        RestaurantLocation location = restaurantLocationRepository.findById(order.getRestaurantId())
                .orElseThrow(() -> new MissingRestaurantLocationException(order.getRestaurantId()));

        Instant requestedAt = Instant.now();
        OrderReadyEvent event = new OrderReadyEvent(
                order.getId(),
                order.getRestaurantId(),
                location.getLatitude(),
                location.getLongitude(),
                requestedAt
        );
        dispatchEventPublisher.publishOrderReady(event);

        log.info("Queued dispatch retry event for orderId={} by actorId={}", order.getId(), actor.getUserId());
        return new RedispatchResponse(
                order.getId(),
                order.getRestaurantId(),
                "QUEUED",
                "Dispatch retry accepted and queued for asynchronous processing.",
                requestedAt
        );
    }

    private boolean hasRole(CustomUserDetails user, String roleAuthority) {
        return user.getAuthorities().stream()
                .anyMatch(authority -> roleAuthority.equals(authority.getAuthority()));
    }

    private void validateCustomerPrincipal(CustomUserDetails customer) {
        if (customer == null || customer.getUserId() == null) {
            throw new AccessDeniedException("Authenticated customer principal is required.");
        }
        if (!hasRole(customer, ROLE_CUSTOMER)) {
            throw new AccessDeniedException("Only customers can create orders.");
        }
    }

    private String normalizeAndValidateIdempotencyKey(String idempotencyKey) {
        if (idempotencyKey == null || idempotencyKey.isBlank()) {
            throw new InvalidIdempotencyKeyException("Idempotency-Key header is required.");
        }
        String normalized = idempotencyKey.trim();
        if (normalized.length() > MAX_IDEMPOTENCY_KEY_LENGTH) {
            throw new InvalidIdempotencyKeyException(
                    "Idempotency-Key must not exceed " + MAX_IDEMPOTENCY_KEY_LENGTH + " characters."
            );
        }
        return normalized;
    }

    private Optional<OrderResponse> findExistingResponse(
            UUID customerId,
            String idempotencyKey,
            String requestHash
    ) {
        Optional<OrderIdempotencyKey> existingKeyOpt =
                idempotencyKeyRepository.findByCustomerIdAndIdempotencyKey(customerId, idempotencyKey);
        if (existingKeyOpt.isEmpty()) {
            return Optional.empty();
        }

        OrderIdempotencyKey existingKey = existingKeyOpt.get();
        if (!existingKey.getRequestHash().equals(requestHash)) {
            throw new IdempotencyConflictException();
        }

        Order existingOrder = orderRepository.findById(existingKey.getOrderId())
                .orElseThrow(() -> new IllegalStateException("Order referenced by idempotency key was not found."));
        return Optional.of(OrderResponse.from(existingOrder));
    }

    private String hashRequest(CreateOrderRequest request, String normalizedAddress) {
        String canonicalPayload = String.join("|",
                request.getRestaurantId().toString(),
                request.getTotalAmount().stripTrailingZeros().toPlainString(),
                normalizedAddress,
                BigDecimal.valueOf(request.getDeliveryLatitude()).stripTrailingZeros().toPlainString(),
                BigDecimal.valueOf(request.getDeliveryLongitude()).stripTrailingZeros().toPlainString()
        );
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] hash = digest.digest(canonicalPayload.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(hash);
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 algorithm is not available.", ex);
        }
    }
}
