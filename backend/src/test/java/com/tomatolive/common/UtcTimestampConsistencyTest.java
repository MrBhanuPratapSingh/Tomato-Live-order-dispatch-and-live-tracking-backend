package com.tomatolive.common;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.tomatolive.modules.auth.entity.AppUser;
import com.tomatolive.modules.auth.entity.UserRole;
import com.tomatolive.modules.auth.repository.AppUserRepository;
import com.tomatolive.modules.dispatch.entity.RiderDispatchProfile;
import com.tomatolive.modules.dispatch.entity.RiderOffer;
import com.tomatolive.modules.dispatch.enums.OfferStatus;
import com.tomatolive.modules.dispatch.messaging.OrderDispatchEventPublisher;
import com.tomatolive.modules.dispatch.repository.RiderDispatchProfileRepository;
import com.tomatolive.modules.dispatch.repository.RiderOfferRepository;
import com.tomatolive.modules.order.dto.CancelOrderResponse;
import com.tomatolive.modules.order.dto.UpdateOrderStatusRequest;
import com.tomatolive.modules.order.entity.Order;
import com.tomatolive.modules.order.entity.OrderIdempotencyKey;
import com.tomatolive.modules.order.enums.OrderStatus;
import com.tomatolive.modules.order.enums.PaymentStatus;
import com.tomatolive.modules.order.repository.OrderIdempotencyKeyRepository;
import com.tomatolive.modules.order.repository.OrderRepository;
import com.tomatolive.modules.order.service.OrderServiceImpl;
import com.tomatolive.modules.payment.entity.PaymentWebhookEvent;
import com.tomatolive.modules.restaurant.dto.UpdateRestaurantLocationRequest;
import com.tomatolive.modules.restaurant.entity.RestaurantLocation;
import com.tomatolive.modules.restaurant.repository.RestaurantLocationRepository;
import com.tomatolive.modules.restaurant.service.RestaurantLocationServiceImpl;
import com.tomatolive.modules.rider.service.RiderLocationService;
import com.tomatolive.modules.tracking.dto.OrderTrackingSnapshot;
import com.tomatolive.modules.tracking.service.EtaCalculator;
import com.tomatolive.modules.tracking.service.OrderTrackingServiceImpl;
import com.tomatolive.security.CustomUserDetails;
import java.lang.reflect.Method;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.TimeZone;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.SimpleTransactionStatus;

class UtcTimestampConsistencyTest {

    private static final Instant FIXED_INSTANT = Instant.parse("2026-12-24T12:30:45Z");
    private static final LocalDateTime EXPECTED_UTC = LocalDateTime.of(2026, 12, 24, 12, 30, 45);

    private static void invokeLifecycle(Object target, String methodName) throws Exception {
        Method method = target.getClass().getDeclaredMethod(methodName);
        method.setAccessible(true);
        method.invoke(target);
    }

    private static void assertCloseToUtcNow(Instant before, LocalDateTime actual, Instant after) {
        Instant actualAsUtc = actual.toInstant(ZoneOffset.UTC);
        assertTrue(!actualAsUtc.isBefore(before.minus(Duration.ofSeconds(1)))
                        && !actualAsUtc.isAfter(after.plus(Duration.ofSeconds(1))),
                () -> "Expected UTC timestamp between " + before + " and " + after + " but got " + actual);
    }

    @Test
    void entityLifecycleCallbacksAlwaysUseUtcRegardlessOfJvmDefaultTimezone() throws Exception {
        TimeZone original = TimeZone.getDefault();
        try {
            for (String zoneId : List.of("Asia/Kolkata", "America/New_York")) {
                TimeZone.setDefault(TimeZone.getTimeZone(zoneId));
                Instant before = Instant.now();

                AppUser user = new AppUser("Test", "test@example.com", "hash", UserRole.CUSTOMER);
                invokeLifecycle(user, "onCreate");

                Order order = new Order(UUID.randomUUID(), UUID.randomUUID(), OrderStatus.PLACED,
                        new BigDecimal("100.00"), "Main St", 28.6, 77.2);
                invokeLifecycle(order, "onCreate");

                OrderIdempotencyKey key = new OrderIdempotencyKey(
                        UUID.randomUUID(), "key-1", "hash", UUID.randomUUID());
                invokeLifecycle(key, "onCreate");

                RiderOffer offer = new RiderOffer(UUID.randomUUID(), UUID.randomUUID(),
                        OfferStatus.PENDING, 1.0, EXPECTED_UTC.plusSeconds(30));
                invokeLifecycle(offer, "onCreate");

                RiderDispatchProfile profile = new RiderDispatchProfile(UUID.randomUUID(), 2, 0);
                invokeLifecycle(profile, "touch");

                RestaurantLocation location = new RestaurantLocation(UUID.randomUUID(), 28.6, 77.2);
                invokeLifecycle(location, "touch");

                PaymentWebhookEvent webhookEvent = new PaymentWebhookEvent();
                invokeLifecycle(webhookEvent, "onCreate");

                Instant after = Instant.now();

                assertCloseToUtcNow(before, user.getCreatedAt(), after);
                assertCloseToUtcNow(before, order.getCreatedAt(), after);
                assertCloseToUtcNow(before, order.getUpdatedAt(), after);
                assertCloseToUtcNow(before, key.getCreatedAt(), after);
                assertCloseToUtcNow(before, offer.getCreatedAt(), after);
                assertCloseToUtcNow(before, profile.getUpdatedAt(), after);
                assertCloseToUtcNow(before, location.getUpdatedAt(), after);
                assertCloseToUtcNow(before, webhookEvent.getReceivedAt(), after);

                invokeLifecycle(order, "onUpdate");
                assertCloseToUtcNow(before, order.getUpdatedAt(), Instant.now());
            }
        } finally {
            TimeZone.setDefault(original);
        }
    }

    @Test
    void servicesEmitUtcTimestampsEvenWithNonUtcJvmAndNonUtcClockZone() {
        TimeZone original = TimeZone.getDefault();
        try {
            TimeZone.setDefault(TimeZone.getTimeZone("Asia/Kolkata"));
            Clock nonUtcZoneClock = Clock.fixed(FIXED_INSTANT, ZoneId.of("Asia/Kolkata"));

            // 1. OrderServiceImpl.updateOrderStatus(DELIVERED) passes UTC LocalDateTime to capacity decrement.
            OrderRepository orderRepo = mock(OrderRepository.class);
            RiderDispatchProfileRepository profileRepo = mock(RiderDispatchProfileRepository.class);
            RiderOfferRepository offerRepo = mock(RiderOfferRepository.class);
            PlatformTransactionManager txManager = mock(PlatformTransactionManager.class);
            when(txManager.getTransaction(any(TransactionDefinition.class)))
                    .thenReturn(new SimpleTransactionStatus());

            UUID orderId = UUID.randomUUID();
            UUID riderId = UUID.randomUUID();
            Order order = new Order(UUID.randomUUID(), UUID.randomUUID(), OrderStatus.PICKED_UP,
                    new BigDecimal("199.00"), "12 MG Road", 28.6, 77.2);
            order.setId(orderId);
            order.setPaymentStatus(PaymentStatus.PAID);
            order.setAssignedRiderId(riderId);
            order.setUpdatedAt(EXPECTED_UTC);

            when(orderRepo.findById(orderId)).thenReturn(Optional.of(order));
            when(orderRepo.saveAndFlush(order)).thenReturn(order);

            OrderServiceImpl orderService = new OrderServiceImpl(
                    orderRepo,
                    mock(OrderIdempotencyKeyRepository.class),
                    mock(AppUserRepository.class),
                    mock(OrderDispatchEventPublisher.class),
                    mock(ApplicationEventPublisher.class),
                    profileRepo,
                    offerRepo,
                    mock(RestaurantLocationRepository.class),
                    txManager,
                    nonUtcZoneClock
            );

            CustomUserDetails rider = new CustomUserDetails(
                    riderId, "rider@example.com", "hash", List.of(new SimpleGrantedAuthority("ROLE_RIDER")));
            orderService.updateOrderStatus(rider, orderId, new UpdateOrderStatusRequest(OrderStatus.DELIVERED));

            verify(profileRepo).tryDecrementActiveOrders(eq(riderId), eq(EXPECTED_UTC));

            // 2. OrderServiceImpl.cancelOrder expires pending offers with UTC respondedAt.
            UUID cancelOrderId = UUID.randomUUID();
            UUID customerId = UUID.randomUUID();
            Order cancelOrder = new Order(customerId, UUID.randomUUID(), OrderStatus.PLACED,
                    new BigDecimal("150.00"), "12 MG Road", 28.6, 77.2);
            cancelOrder.setId(cancelOrderId);
            RiderOffer pendingOffer = new RiderOffer(cancelOrderId, UUID.randomUUID(),
                    OfferStatus.PENDING, 1.0, EXPECTED_UTC.plusSeconds(30));
            pendingOffer.setId(UUID.randomUUID());

            when(offerRepo.findByOrderIdAndStatusForUpdate(cancelOrderId, OfferStatus.PENDING))
                    .thenReturn(List.of(pendingOffer));
            when(orderRepo.findByIdForUpdate(cancelOrderId)).thenReturn(Optional.of(cancelOrder));
            when(orderRepo.saveAndFlush(cancelOrder)).thenReturn(cancelOrder);

            CustomUserDetails customer = new CustomUserDetails(
                    customerId, "cust@example.com", "hash", List.of(new SimpleGrantedAuthority("ROLE_CUSTOMER")));
            CancelOrderResponse cancelResponse = orderService.cancelOrder(customer, cancelOrderId, null);

            assertEquals(EXPECTED_UTC, pendingOffer.getRespondedAt());
            assertEquals(FIXED_INSTANT, cancelResponse.cancelledAt());

            // 3. RestaurantLocationServiceImpl.upsertLocation stores UTC updatedAt.
            RestaurantLocationRepository locationRepo = mock(RestaurantLocationRepository.class);
            UUID restaurantId = UUID.randomUUID();
            when(locationRepo.findById(restaurantId)).thenReturn(Optional.empty());
            when(locationRepo.saveAndFlush(any(RestaurantLocation.class)))
                    .thenAnswer(invocation -> invocation.getArgument(0));

            RestaurantLocationServiceImpl locationService =
                    new RestaurantLocationServiceImpl(locationRepo, mock(AppUserRepository.class), nonUtcZoneClock);
            CustomUserDetails restaurant = new CustomUserDetails(
                    restaurantId, "rest@example.com", "hash", List.of(new SimpleGrantedAuthority("ROLE_RESTAURANT")));
            locationService.upsertLocation(restaurant, restaurantId, new UpdateRestaurantLocationRequest(28.6, 77.2));

            ArgumentCaptor<RestaurantLocation> locCaptor = ArgumentCaptor.forClass(RestaurantLocation.class);
            verify(locationRepo).saveAndFlush(locCaptor.capture());
            assertEquals(EXPECTED_UTC, locCaptor.getValue().getUpdatedAt());

            // 4. OrderTrackingServiceImpl interprets Order.updatedAt strictly as UTC.
            Order trackedOrder = new Order(customerId, restaurantId, OrderStatus.PLACED,
                    new BigDecimal("199.00"), "12 MG Road", 28.6, 77.2);
            trackedOrder.setId(orderId);
            trackedOrder.setUpdatedAt(EXPECTED_UTC);
            when(orderRepo.findById(orderId)).thenReturn(Optional.of(trackedOrder));
            when(locationRepo.findById(restaurantId)).thenReturn(Optional.empty());

            OrderTrackingServiceImpl trackingService = new OrderTrackingServiceImpl(
                    orderRepo,
                    locationRepo,
                    mock(RiderLocationService.class),
                    mock(EtaCalculator.class),
                    nonUtcZoneClock
            );

            OrderTrackingSnapshot snapshot = trackingService.getTrackingSnapshot(customer, orderId);
            assertEquals(FIXED_INSTANT, snapshot.updatedAt());
        } finally {
            TimeZone.setDefault(original);
        }
    }
}
