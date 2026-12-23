package com.tomatolive.modules.support.service;

import com.tomatolive.modules.order.enums.OrderStatus;
import com.tomatolive.modules.order.enums.PaymentStatus;
import com.tomatolive.modules.support.config.SupportProperties;
import com.tomatolive.modules.support.dto.DelayClassification;
import com.tomatolive.modules.support.dto.DispatchDiagnostics;
import com.tomatolive.modules.support.dto.NearbyRiderAvailability;
import com.tomatolive.modules.support.dto.OrderDiagnostics;
import com.tomatolive.modules.support.dto.PaymentDiagnostics;
import com.tomatolive.modules.support.enums.DelayReason;
import com.tomatolive.modules.tracking.dto.OrderTrackingSnapshot;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

/**
 * Deterministic, read-only delay reason classifier grounded strictly in verified backend facts.
 * Never infers exact transition timestamps from generic {@code Order.updatedAt}, never fabricates
 * ETA or rider coordinates, and returns {@link DelayReason#UNKNOWN} when evidence is insufficient.
 *
 * <p>Priority order:
 * <ol>
 *   <li>{@code UNKNOWN} — missing snapshot/status</li>
 *   <li>{@code ORDER_CANCELLED} / {@code ORDER_DELIVERED} — terminal states</li>
 *   <li>{@code PAYMENT_PENDING} — {@code PLACED} with unconfirmed payment</li>
 *   <li>{@code MISSING_RESTAURANT_LOCATION} — unassigned {@code READY} without pickup coords</li>
 *   <li>{@code RIDER_OFFLINE} — assigned rider offline on {@code READY}/{@code PICKED_UP}</li>
 *   <li>{@code NO_NEARBY_RIDERS} — unassigned {@code READY} with 0 online riders in search radius</li>
 *   <li>{@code OFFER_EXPIRED_OR_REJECTED} — unassigned {@code READY} with expired/rejected offers</li>
 *   <li>{@code DISPATCH_IN_PROGRESS} — unassigned {@code READY} with active pending offer</li>
 *   <li>{@code KITCHEN_PREP_DELAY} — {@code ACCEPTED} exceeding kitchen threshold using verified payment acceptance time</li>
 *   <li>{@code RIDER_EN_ROUTE_TO_PICKUP_DELAY} — assigned online {@code READY} exceeding pickup threshold using verified offer acceptance time</li>
 *   <li>{@code DELIVERY_IN_PROGRESS_DELAY} — online {@code PICKED_UP} exceeding delivery threshold using verified pickup time</li>
 *   <li>{@code ON_TRACK} — verified normal progress within configured thresholds</li>
 *   <li>{@code UNKNOWN} — insufficient timestamp/dispatch evidence</li>
 * </ol>
 */
@Component
public class DelayReasonClassifier {

    private final SupportProperties properties;
    private final Clock clock;

    @Autowired
    public DelayReasonClassifier(SupportProperties properties) {
        this(properties, Clock.systemUTC());
    }

    public DelayReasonClassifier(SupportProperties properties, Clock clock) {
        this.properties = properties;
        this.clock = clock;
    }

    public DelayClassification classify(OrderDiagnostics diagnostics) {
        if (diagnostics == null || diagnostics.trackingSnapshot() == null
                || diagnostics.trackingSnapshot().status() == null) {
            return new DelayClassification(
                    DelayReason.UNKNOWN,
                    "UNKNOWN",
                    "Insufficient order data to classify order status.",
                    List.of("trackingSnapshotMissing=true")
            );
        }

        OrderTrackingSnapshot snapshot = diagnostics.trackingSnapshot();
        PaymentDiagnostics payment = diagnostics.payment();
        DispatchDiagnostics dispatch = diagnostics.dispatch();
        NearbyRiderAvailability nearby = diagnostics.nearbyRiders();
        OrderStatus status = snapshot.status();
        Instant now = clock.instant();

        List<String> baseEvidence = new ArrayList<>();
        baseEvidence.add("orderStatus=" + status);
        if (payment != null && payment.paymentStatus() != null) {
            baseEvidence.add("paymentStatus=" + payment.paymentStatus());
        }

        // 1. Terminal states
        if (status == OrderStatus.CANCELLED) {
            return new DelayClassification(
                    DelayReason.ORDER_CANCELLED,
                    "INFO",
                    "This order has been cancelled.",
                    baseEvidence
            );
        }
        if (status == OrderStatus.DELIVERED) {
            return new DelayClassification(
                    DelayReason.ORDER_DELIVERED,
                    "INFO",
                    "This order has been delivered.",
                    baseEvidence
            );
        }

        // 2. Payment-first gate on PLACED orders
        if (status == OrderStatus.PLACED) {
            if (payment == null || payment.paymentStatus() == null) {
                baseEvidence.add("paymentDiagnosticsMissing=true");
                return new DelayClassification(
                        DelayReason.UNKNOWN,
                        "UNKNOWN",
                        "Payment status is unavailable for this placed order.",
                        baseEvidence
                );
            }
            if (payment.paymentStatus() == PaymentStatus.PENDING) {
                return new DelayClassification(
                        DelayReason.PAYMENT_PENDING,
                        "MEDIUM",
                        "Order is awaiting confirmed payment before it can be accepted.",
                        baseEvidence
                );
            }
            return new DelayClassification(
                    DelayReason.ON_TRACK,
                    "NONE",
                    "Payment is confirmed and the order is waiting to be accepted by the restaurant.",
                    baseEvidence
            );
        }

        // 3. Kitchen preparation (ACCEPTED)
        if (status == OrderStatus.ACCEPTED) {
            Instant acceptedAt = payment != null ? payment.verifiedPaidAcceptedAt() : null;
            if (acceptedAt == null) {
                baseEvidence.add("verifiedAcceptedAt=unavailable");
                return new DelayClassification(
                        DelayReason.UNKNOWN,
                        "UNKNOWN",
                        "Order is being prepared, but no verified acceptance timestamp is available to assess kitchen delay.",
                        baseEvidence
                );
            }
            long elapsedMinutes = minutesBetween(acceptedAt, now);
            baseEvidence.add("verifiedAcceptedAt=" + acceptedAt);
            baseEvidence.add("elapsedSinceAcceptanceMinutes=" + elapsedMinutes);
            baseEvidence.add("kitchenPrepDelayThresholdMinutes=" + properties.getKitchenPrepDelayMinutes());

            if (elapsedMinutes >= properties.getKitchenPrepDelayMinutes()) {
                return new DelayClassification(
                        DelayReason.KITCHEN_PREP_DELAY,
                        "MEDIUM",
                        "Kitchen preparation has exceeded the configured threshold.",
                        baseEvidence
                );
            }
            return new DelayClassification(
                    DelayReason.ON_TRACK,
                    "NONE",
                    "Order is being prepared within the expected timeframe.",
                    baseEvidence
            );
        }

        // 4. READY state (unassigned dispatch vs assigned rider en route to pickup)
        if (status == OrderStatus.READY) {
            if (snapshot.assignedRiderId() == null) {
                boolean restaurantConfigured = dispatch != null
                        ? dispatch.restaurantLocationConfigured()
                        : snapshot.restaurantLocation() != null;
                baseEvidence.add("restaurantLocationConfigured=" + restaurantConfigured);

                if (!restaurantConfigured) {
                    return new DelayClassification(
                            DelayReason.MISSING_RESTAURANT_LOCATION,
                            "HIGH",
                            "Dispatch cannot search for nearby riders because the restaurant pickup location is missing.",
                            baseEvidence
                    );
                }

                if (nearby != null && nearby.checked() && nearby.onlineRiderCount() != null) {
                    baseEvidence.add("nearbyOnlineRiderCount=" + nearby.onlineRiderCount());
                    baseEvidence.add("searchRadiusKm=" + nearby.searchRadiusKm());
                    if (nearby.onlineRiderCount() == 0) {
                        return new DelayClassification(
                                DelayReason.NO_NEARBY_RIDERS,
                                "HIGH",
                                "No online riders are currently available within the dispatch search radius.",
                                baseEvidence
                        );
                    }
                }

                if (dispatch != null) {
                    baseEvidence.add("pendingOffers=" + dispatch.pendingOffers());
                    baseEvidence.add("expiredOffers=" + dispatch.expiredOffers());
                    baseEvidence.add("rejectedOffers=" + dispatch.rejectedOffers());

                    if (dispatch.expiredOffers() > 0 || dispatch.rejectedOffers() > 0) {
                        return new DelayClassification(
                                DelayReason.OFFER_EXPIRED_OR_REJECTED,
                                "MEDIUM",
                                "One or more previous rider offers expired or were rejected before assignment.",
                                baseEvidence
                        );
                    }
                    if (dispatch.pendingOffers() > 0) {
                        return new DelayClassification(
                                DelayReason.DISPATCH_IN_PROGRESS,
                                "LOW",
                                "A dispatch offer is pending rider acceptance.",
                                baseEvidence
                        );
                    }
                }

                baseEvidence.add("dispatchOffersInsufficient=true");
                return new DelayClassification(
                        DelayReason.UNKNOWN,
                        "UNKNOWN",
                        "Order is ready and unassigned, but there is insufficient dispatch evidence to determine a delay reason.",
                        baseEvidence
                );
            }

            // READY with assigned rider
            baseEvidence.add("riderOnline=" + snapshot.riderOnline());
            if (!snapshot.riderOnline()) {
                return new DelayClassification(
                        DelayReason.RIDER_OFFLINE,
                        "HIGH",
                        "The assigned rider's live GPS signal has expired or is offline.",
                        baseEvidence
                );
            }

            Instant riderAcceptedAt = dispatch != null ? dispatch.verifiedRiderAcceptedAt() : null;
            if (riderAcceptedAt == null) {
                baseEvidence.add("verifiedRiderAcceptedAt=unavailable");
                return new DelayClassification(
                        DelayReason.UNKNOWN,
                        "UNKNOWN",
                        "Rider is assigned and online, but no verified offer acceptance timestamp is available to assess pickup delay.",
                        baseEvidence
                );
            }

            long elapsedMinutes = minutesBetween(riderAcceptedAt, now);
            baseEvidence.add("verifiedRiderAcceptedAt=" + riderAcceptedAt);
            baseEvidence.add("elapsedSinceRiderAcceptedMinutes=" + elapsedMinutes);
            baseEvidence.add("pickupDelayThresholdMinutes=" + properties.getPickupDelayMinutes());

            if (elapsedMinutes >= properties.getPickupDelayMinutes()) {
                return new DelayClassification(
                        DelayReason.RIDER_EN_ROUTE_TO_PICKUP_DELAY,
                        "MEDIUM",
                        "The assigned rider has not picked up the order within the configured pickup threshold.",
                        baseEvidence
                );
            }
            return new DelayClassification(
                    DelayReason.ON_TRACK,
                    "NONE",
                    "The assigned rider is online and heading to the restaurant within the expected timeframe.",
                    baseEvidence
            );
        }

        // 5. PICKED_UP state
        if (status == OrderStatus.PICKED_UP) {
            baseEvidence.add("riderOnline=" + snapshot.riderOnline());
            if (!snapshot.riderOnline()) {
                return new DelayClassification(
                        DelayReason.RIDER_OFFLINE,
                        "HIGH",
                        "The assigned rider's live GPS signal has expired or is offline during delivery.",
                        baseEvidence
                );
            }

            Instant pickedUpAt = diagnostics.verifiedPickedUpAt();
            if (pickedUpAt == null) {
                baseEvidence.add("verifiedPickedUpAt=unavailable");
                return new DelayClassification(
                        DelayReason.UNKNOWN,
                        "UNKNOWN",
                        "Order is picked up and rider is online, but no verified pickup timestamp is persisted to assess transit delay.",
                        baseEvidence
                );
            }

            long elapsedMinutes = minutesBetween(pickedUpAt, now);
            baseEvidence.add("verifiedPickedUpAt=" + pickedUpAt);
            baseEvidence.add("elapsedSincePickupMinutes=" + elapsedMinutes);
            baseEvidence.add("deliveryDelayThresholdMinutes=" + properties.getDeliveryDelayMinutes());

            if (elapsedMinutes >= properties.getDeliveryDelayMinutes()) {
                return new DelayClassification(
                        DelayReason.DELIVERY_IN_PROGRESS_DELAY,
                        "MEDIUM",
                        "Delivery transit time has exceeded the configured delivery threshold.",
                        baseEvidence
                );
            }
            return new DelayClassification(
                    DelayReason.ON_TRACK,
                    "NONE",
                    "Delivery is progressing within the expected timeframe.",
                    baseEvidence
            );
        }

        return new DelayClassification(
                DelayReason.UNKNOWN,
                "UNKNOWN",
                "Insufficient evidence to classify order state.",
                baseEvidence
        );
    }

    private long minutesBetween(Instant start, Instant end) {
        if (start.isAfter(end)) {
            return 0L;
        }
        return Duration.between(start, end).toMinutes();
    }
}
