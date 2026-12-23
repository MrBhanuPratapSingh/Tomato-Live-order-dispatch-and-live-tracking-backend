package com.tomatolive.modules.support.service;

import com.tomatolive.modules.dispatch.config.DispatchProperties;
import com.tomatolive.modules.dispatch.entity.RiderOffer;
import com.tomatolive.modules.dispatch.enums.OfferStatus;
import com.tomatolive.modules.dispatch.repository.RiderOfferRepository;
import com.tomatolive.modules.order.entity.Order;
import com.tomatolive.modules.order.enums.OrderStatus;
import com.tomatolive.modules.order.exception.OrderNotFoundException;
import com.tomatolive.modules.order.repository.OrderRepository;
import com.tomatolive.modules.payment.entity.PaymentWebhookEvent;
import com.tomatolive.modules.payment.enums.WebhookProcessingStatus;
import com.tomatolive.modules.payment.repository.PaymentWebhookEventRepository;
import com.tomatolive.modules.payment.service.PaymentWebhookServiceImpl;
import com.tomatolive.modules.rider.service.RiderLocationService;
import com.tomatolive.modules.support.dto.DispatchDiagnostics;
import com.tomatolive.modules.support.dto.NearbyRiderAvailability;
import com.tomatolive.modules.support.dto.OrderDiagnostics;
import com.tomatolive.modules.support.dto.PaymentDiagnostics;
import com.tomatolive.modules.tracking.dto.LocationPointDto;
import com.tomatolive.modules.tracking.dto.OrderTrackingSnapshot;
import com.tomatolive.modules.tracking.service.OrderTrackingService;
import com.tomatolive.security.CustomUserDetails;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Reuses existing tracking, order, payment, dispatch, and rider-location services to collect
 * verified, sanitized facts without mutating PostgreSQL records or exposing personal data.
 */
@Service
public class SupportToolServiceImpl implements SupportToolService {

    private final OrderTrackingService orderTrackingService;
    private final OrderRepository orderRepository;
    private final PaymentWebhookEventRepository paymentWebhookEventRepository;
    private final RiderOfferRepository riderOfferRepository;
    private final RiderLocationService riderLocationService;
    private final DispatchProperties dispatchProperties;

    public SupportToolServiceImpl(
            OrderTrackingService orderTrackingService,
            OrderRepository orderRepository,
            PaymentWebhookEventRepository paymentWebhookEventRepository,
            RiderOfferRepository riderOfferRepository,
            RiderLocationService riderLocationService,
            DispatchProperties dispatchProperties
    ) {
        this.orderTrackingService = orderTrackingService;
        this.orderRepository = orderRepository;
        this.paymentWebhookEventRepository = paymentWebhookEventRepository;
        this.riderOfferRepository = riderOfferRepository;
        this.riderLocationService = riderLocationService;
        this.dispatchProperties = dispatchProperties;
    }

    @Override
    @Transactional(readOnly = true)
    public OrderTrackingSnapshot getOrderTrackingSnapshot(CustomUserDetails actor, UUID orderId) {
        return orderTrackingService.getTrackingSnapshot(actor, orderId);
    }

    @Override
    @Transactional(readOnly = true)
    public PaymentDiagnostics getOrderPaymentStatus(CustomUserDetails actor, UUID orderId) {
        // Reuse existing owning-CUSTOMER / ADMIN authorization check before reading payment data.
        OrderTrackingSnapshot snapshot = orderTrackingService.getTrackingSnapshot(actor, orderId);
        return buildPaymentDiagnostics(snapshot.orderId());
    }

    @Override
    @Transactional(readOnly = true)
    public DispatchDiagnostics getOrderDispatchAttempts(CustomUserDetails actor, UUID orderId) {
        OrderTrackingSnapshot snapshot = orderTrackingService.getTrackingSnapshot(actor, orderId);
        return buildDispatchDiagnostics(snapshot);
    }

    @Override
    @Transactional(readOnly = true)
    public NearbyRiderAvailability checkNearbyOnlineRiders(CustomUserDetails actor, UUID orderId) {
        OrderTrackingSnapshot snapshot = orderTrackingService.getTrackingSnapshot(actor, orderId);
        return buildNearbyRiderAvailability(snapshot);
    }

    @Override
    @Transactional(readOnly = true)
    public OrderDiagnostics collectOrderDiagnostics(CustomUserDetails actor, UUID orderId) {
        OrderTrackingSnapshot snapshot = orderTrackingService.getTrackingSnapshot(actor, orderId);
        List<String> toolsUsed = new ArrayList<>();
        toolsUsed.add(TOOL_TRACKING_SNAPSHOT);

        PaymentDiagnostics payment = buildPaymentDiagnostics(snapshot.orderId());
        toolsUsed.add(TOOL_PAYMENT_STATUS);

        DispatchDiagnostics dispatch = buildDispatchDiagnostics(snapshot);
        toolsUsed.add(TOOL_DISPATCH_ATTEMPTS);

        NearbyRiderAvailability nearby = buildNearbyRiderAvailability(snapshot);
        if (nearby.checked()) {
            toolsUsed.add(TOOL_NEARBY_ONLINE_RIDERS);
        }

        // Note: orders table does not persist a dedicated picked_up_at timestamp yet.
        // We intentionally pass null rather than inferring it from generic Order.updatedAt.
        return new OrderDiagnostics(snapshot, payment, dispatch, nearby, null, toolsUsed);
    }

    private PaymentDiagnostics buildPaymentDiagnostics(UUID orderId) {
        Order order = orderRepository.findById(orderId)
                .orElseThrow(() -> new OrderNotFoundException(orderId));

        List<PaymentWebhookEvent> events = paymentWebhookEventRepository.findByOrderIdOrderByReceivedAtDesc(orderId);
        PaymentWebhookEvent latest = events.isEmpty() ? null : events.get(0);

        Instant verifiedPaidAcceptedAt = null;
        for (PaymentWebhookEvent event : events) {
            // PaymentWebhookServiceImpl records PROCESSED strictly inside the same transaction
            // that transitions PLACED -> ACCEPTED (CANCELLED/already-advanced events record IGNORED).
            if (PaymentWebhookServiceImpl.EVENT_PAYMENT_SUCCEEDED.equals(event.getEventType())
                    && event.getProcessingStatus() == WebhookProcessingStatus.PROCESSED
                    && event.getProcessedAt() != null) {
                verifiedPaidAcceptedAt = toUtcInstant(event.getProcessedAt());
                break;
            }
        }

        List<String> evidence = new ArrayList<>();
        evidence.add("paymentStatus=" + order.getPaymentStatus());
        evidence.add("webhookEventCount=" + events.size());
        if (latest != null) {
            evidence.add("latestWebhookType=" + latest.getEventType());
            evidence.add("latestWebhookStatus=" + latest.getProcessingStatus());
        }
        if (verifiedPaidAcceptedAt != null) {
            evidence.add("verifiedPaidAcceptedAt=" + verifiedPaidAcceptedAt);
        }

        return new PaymentDiagnostics(
                order.getPaymentStatus(),
                events.size(),
                latest != null ? latest.getEventType() : null,
                latest != null ? latest.getProcessingStatus() : null,
                latest != null ? toUtcInstant(latest.getReceivedAt()) : null,
                verifiedPaidAcceptedAt,
                evidence
        );
    }

    private DispatchDiagnostics buildDispatchDiagnostics(OrderTrackingSnapshot snapshot) {
        List<RiderOffer> offers = riderOfferRepository.findByOrderId(snapshot.orderId());

        int pending = 0;
        int accepted = 0;
        int rejected = 0;
        int expired = 0;
        Instant verifiedRiderAcceptedAt = null;
        Instant latestExpiresAt = null;

        for (RiderOffer offer : offers) {
            OfferStatus status = offer.getStatus();
            if (status == OfferStatus.PENDING) {
                pending++;
            } else if (status == OfferStatus.ACCEPTED) {
                accepted++;
                if (offer.getRespondedAt() != null) {
                    verifiedRiderAcceptedAt = toUtcInstant(offer.getRespondedAt());
                }
            } else if (status == OfferStatus.REJECTED) {
                rejected++;
            } else if (status == OfferStatus.EXPIRED) {
                expired++;
            }

            Instant expiresAt = toUtcInstant(offer.getExpiresAt());
            if (expiresAt != null && (latestExpiresAt == null || expiresAt.isAfter(latestExpiresAt))) {
                latestExpiresAt = expiresAt;
            }
        }

        boolean restaurantLocationConfigured = snapshot.restaurantLocation() != null;
        List<String> evidence = new ArrayList<>();
        evidence.add("restaurantLocationConfigured=" + restaurantLocationConfigured);
        evidence.add("totalOffers=" + offers.size());
        evidence.add("pendingOffers=" + pending);
        evidence.add("acceptedOffers=" + accepted);
        evidence.add("rejectedOffers=" + rejected);
        evidence.add("expiredOffers=" + expired);
        if (verifiedRiderAcceptedAt != null) {
            evidence.add("verifiedRiderAcceptedAt=" + verifiedRiderAcceptedAt);
        }

        return new DispatchDiagnostics(
                offers.size(),
                pending,
                accepted,
                rejected,
                expired,
                restaurantLocationConfigured,
                verifiedRiderAcceptedAt,
                latestExpiresAt,
                evidence
        );
    }

    private NearbyRiderAvailability buildNearbyRiderAvailability(OrderTrackingSnapshot snapshot) {
        double radiusKm = dispatchProperties.getSearchRadiusKm();
        int maxCandidates = dispatchProperties.getMaxCandidates();

        if (snapshot.status() != OrderStatus.READY) {
            return new NearbyRiderAvailability(
                    false,
                    null,
                    radiusKm,
                    maxCandidates,
                    List.of("nearbyRiderCheckSkipped=status_" + snapshot.status())
            );
        }
        if (snapshot.assignedRiderId() != null) {
            return new NearbyRiderAvailability(
                    false,
                    null,
                    radiusKm,
                    maxCandidates,
                    List.of("nearbyRiderCheckSkipped=rider_already_assigned")
            );
        }
        LocationPointDto restaurant = snapshot.restaurantLocation();
        if (restaurant == null) {
            return new NearbyRiderAvailability(
                    false,
                    null,
                    radiusKm,
                    maxCandidates,
                    List.of("nearbyRiderCheckSkipped=missing_restaurant_location")
            );
        }

        // Strictly read-only count — never calls findNearbyOnlineRiders() which lazily prunes Redis GEO.
        int count = riderLocationService.countNearbyOnlineRiders(
                restaurant.latitude(),
                restaurant.longitude(),
                radiusKm,
                maxCandidates
        );

        return new NearbyRiderAvailability(
                true,
                count,
                radiusKm,
                maxCandidates,
                List.of(
                        "nearbyOnlineRiderCount=" + count,
                        "searchRadiusKm=" + radiusKm
                )
        );
    }

    private Instant toUtcInstant(LocalDateTime value) {
        return value != null ? value.toInstant(ZoneOffset.UTC) : null;
    }
}
