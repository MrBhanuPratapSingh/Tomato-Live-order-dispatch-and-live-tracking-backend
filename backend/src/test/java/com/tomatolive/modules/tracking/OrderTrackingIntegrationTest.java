package com.tomatolive.modules.tracking;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.asyncDispatch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.request;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.tomatolive.common.exception.GlobalExceptionHandler;
import com.tomatolive.config.CorsConfig;
import com.tomatolive.config.SecurityConfig;
import com.tomatolive.modules.auth.entity.AppUser;
import com.tomatolive.modules.auth.entity.UserRole;
import com.tomatolive.modules.auth.repository.AppUserRepository;
import com.tomatolive.modules.dispatch.config.DispatchProperties;
import com.tomatolive.modules.dispatch.entity.RiderDispatchProfile;
import com.tomatolive.modules.dispatch.entity.RiderOffer;
import com.tomatolive.modules.dispatch.enums.OfferStatus;
import com.tomatolive.modules.dispatch.messaging.OrderDispatchEventPublisher;
import com.tomatolive.modules.dispatch.repository.RiderDispatchProfileRepository;
import com.tomatolive.modules.dispatch.repository.RiderOfferRepository;
import com.tomatolive.modules.dispatch.service.DispatchService;
import com.tomatolive.modules.dispatch.service.DispatchServiceImpl;
import com.tomatolive.modules.order.dto.UpdateOrderStatusRequest;
import com.tomatolive.modules.order.entity.Order;
import com.tomatolive.modules.order.enums.OrderStatus;
import com.tomatolive.modules.order.enums.PaymentStatus;
import com.tomatolive.modules.order.repository.OrderIdempotencyKeyRepository;
import com.tomatolive.modules.order.repository.OrderRepository;
import com.tomatolive.modules.order.service.OrderService;
import com.tomatolive.modules.order.service.OrderServiceImpl;
import com.tomatolive.modules.restaurant.entity.RestaurantLocation;
import com.tomatolive.modules.restaurant.repository.RestaurantLocationRepository;
import com.tomatolive.modules.rider.dto.UpdateRiderLocationRequest;
import com.tomatolive.modules.rider.service.RiderLocationService;
import com.tomatolive.modules.rider.service.RiderLocationServiceImpl;
import com.tomatolive.modules.tracking.config.TrackingProperties;
import com.tomatolive.modules.tracking.controller.OrderTrackingController;
import com.tomatolive.modules.tracking.listener.TrackingEventListener;
import com.tomatolive.modules.tracking.scheduler.TrackingMaintenanceScheduler;
import com.tomatolive.modules.tracking.service.EtaCalculator;
import com.tomatolive.modules.tracking.service.OrderTrackingHub;
import com.tomatolive.modules.tracking.service.OrderTrackingService;
import com.tomatolive.modules.tracking.service.OrderTrackingServiceImpl;
import com.tomatolive.security.CustomUserDetails;
import com.tomatolive.security.CustomUserDetailsService;
import com.tomatolive.security.JwtAuthenticationFilter;
import com.tomatolive.security.JwtService;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.data.geo.Point;
import org.springframework.data.redis.core.GeoOperations;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.TransactionException;
import org.springframework.transaction.annotation.EnableTransactionManagement;
import org.springframework.transaction.support.AbstractPlatformTransactionManager;
import org.springframework.transaction.support.DefaultTransactionStatus;

/**
 * Full-stack M5 backend integration test wiring real Spring Security, JWT filter,
 * OrderTrackingController, OrderTrackingServiceImpl, OrderTrackingHub, TrackingEventListener,
 * TrackingMaintenanceScheduler, EtaCalculator, OrderServiceImpl, DispatchServiceImpl, and
 * RiderLocationServiceImpl against in-memory repository and Redis stubs (no Testcontainers in pom.xml).
 */
@WebMvcTest(OrderTrackingController.class)
@Import({
        SecurityConfig.class,
        CorsConfig.class,
        JwtAuthenticationFilter.class,
        GlobalExceptionHandler.class,
        TrackingProperties.class,
        EtaCalculator.class,
        OrderTrackingHub.class,
        TrackingEventListener.class,
        TrackingMaintenanceScheduler.class,
        OrderTrackingIntegrationTest.IntegrationTestConfig.class
})
@TestPropertySource(properties = {
        "app.jwt.secret=integration-test-secret-key-must-be-at-least-32-bytes",
        "app.jwt.expiration-ms=3600000",
        "app.tracking.sse-timeout-ms=30000"
})
class OrderTrackingIntegrationTest {

    private static final Instant START_TIME = Instant.parse("2026-12-23T18:30:00Z");

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private JwtService jwtService;

    @Autowired
    private CustomUserDetailsService userDetailsService;

    @Autowired
    private OrderRepository orderRepository;

    @Autowired
    private RestaurantLocationRepository restaurantLocationRepository;

    @Autowired
    private RiderOfferRepository offerRepository;

    @Autowired
    private RiderDispatchProfileRepository profileRepository;

    @Autowired
    private OrderService orderService;

    @Autowired
    private DispatchService dispatchService;

    @Autowired
    private RiderLocationService riderLocationService;

    @Autowired
    private OrderTrackingHub trackingHub;

    @Autowired
    private TrackingMaintenanceScheduler maintenanceScheduler;

    @Autowired
    private InMemoryRedisStore redisStore;

    @Autowired
    private MutableClock clock;

    private AppUser customer;
    private AppUser otherCustomer;
    private AppUser restaurant;
    private AppUser rider;
    private AppUser admin;
    private String customerJwt;
    private String otherCustomerJwt;
    private String restaurantJwt;
    private String riderJwt;
    private String adminJwt;

    @BeforeEach
    void setUp() {
        clock.set(START_TIME);
        redisStore.clear();

        customer = user("Owner Customer", "owner@example.com", UserRole.CUSTOMER);
        otherCustomer = user("Other Customer", "other@example.com", UserRole.CUSTOMER);
        restaurant = user("Tomato Kitchen", "kitchen@example.com", UserRole.RESTAURANT);
        rider = user("Fast Rider", "rider@example.com", UserRole.RIDER);
        admin = user("System Admin", "admin@example.com", UserRole.ADMIN);

        customerJwt = jwtService.generateToken(customer);
        otherCustomerJwt = jwtService.generateToken(otherCustomer);
        restaurantJwt = jwtService.generateToken(restaurant);
        riderJwt = jwtService.generateToken(rider);
        adminJwt = jwtService.generateToken(admin);

        stubUser(customer);
        stubUser(otherCustomer);
        stubUser(restaurant);
        stubUser(rider);
        stubUser(admin);
    }

    @Test
    void endToEndTrackingFlowDeliversAllEventsInOrderAndClosesOnDelivered() throws Exception {
        UUID orderId = UUID.randomUUID();
        UUID offerId = UUID.randomUUID();

        Order order = new Order(customer.getId(), restaurant.getId(), OrderStatus.PLACED,
                new BigDecimal("350.00"), "221B Baker St", 28.6319, 77.2090);
        order.setId(orderId);
        order.setPaymentStatus(PaymentStatus.PAID);
        order.setUpdatedAt(LocalDateTime.now());

        when(orderRepository.findById(orderId)).thenReturn(Optional.of(order));
        when(orderRepository.findByIdForUpdate(orderId)).thenReturn(Optional.of(order));
        when(orderRepository.saveAndFlush(any(Order.class))).thenAnswer(inv -> inv.getArgument(0));
        when(restaurantLocationRepository.findById(restaurant.getId()))
                .thenReturn(Optional.of(new RestaurantLocation(restaurant.getId(), 28.6139, 77.2090)));

        RiderOffer offer = new RiderOffer(
                orderId, rider.getId(), OfferStatus.PENDING, 0.8,
                LocalDateTime.ofInstant(clock.instant().plusSeconds(30), ZoneOffset.UTC)
        );
        offer.setId(offerId);
        when(offerRepository.findByIdForUpdate(offerId)).thenReturn(Optional.of(offer));
        when(offerRepository.saveAndFlush(any(RiderOffer.class))).thenAnswer(inv -> inv.getArgument(0));
        when(profileRepository.findById(rider.getId()))
                .thenReturn(Optional.of(new RiderDispatchProfile(rider.getId(), 1, 0)));
        when(profileRepository.tryIncrementActiveOrders(eq(rider.getId()), any(LocalDateTime.class))).thenReturn(1);
        when(profileRepository.tryDecrementActiveOrders(eq(rider.getId()), any(LocalDateTime.class))).thenReturn(1);

        // 1. Customer opens SSE stream with valid Bearer JWT
        MvcResult sseResult = mockMvc.perform(get("/api/orders/{id}/track", orderId)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + customerJwt)
                        .accept(MediaType.TEXT_EVENT_STREAM))
                .andExpect(request().asyncStarted())
                .andExpect(status().isOk())
                .andExpect(header().string(HttpHeaders.CONTENT_TYPE, "text/event-stream;charset=UTF-8"))
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-cache"))
                .andExpect(header().string("X-Accel-Buffering", "no"))
                .andReturn();

        assertEquals(1, trackingHub.getActiveOrderCount());
        assertEquals(1, trackingHub.getActiveSubscriptionCount());

        // 2. Restaurant advances PLACED -> ACCEPTED -> READY
        orderService.updateOrderStatus(details(restaurant), orderId, new UpdateOrderStatusRequest(OrderStatus.ACCEPTED));
        orderService.updateOrderStatus(details(restaurant), orderId, new UpdateOrderStatusRequest(OrderStatus.READY));

        // 3. Rider is online in Redis, then accepts dispatch offer
        riderLocationService.updateLocation(details(rider), rider.getId(), new UpdateRiderLocationRequest(28.6050, 77.2090));
        dispatchService.acceptOffer(details(rider), rider.getId(), offerId);

        // 4. Rider sends a newer GPS ping
        clock.advanceSeconds(5);
        riderLocationService.updateLocation(details(rider), rider.getId(), new UpdateRiderLocationRequest(28.6120, 77.2090));

        // 5. Rider goes offline (TTL expires) -> single rider-offline event; repeat sweep sends nothing
        clock.advanceSeconds(65);
        maintenanceScheduler.checkOfflineRiders();
        maintenanceScheduler.checkOfflineRiders();

        // 6. Rider comes back online and delivers the order
        clock.advanceSeconds(5);
        riderLocationService.updateLocation(details(rider), rider.getId(), new UpdateRiderLocationRequest(28.6200, 77.2090));
        orderService.updateOrderStatus(details(rider), orderId, new UpdateOrderStatusRequest(OrderStatus.PICKED_UP));
        orderService.updateOrderStatus(details(rider), orderId, new UpdateOrderStatusRequest(OrderStatus.DELIVERED));

        // Hub must be completely cleaned up after terminal DELIVERED status
        assertEquals(0, trackingHub.getActiveOrderCount());
        assertEquals(0, trackingHub.getActiveSubscriptionCount());

        // Final async completion dispatch must succeed under DispatcherType.ASYNC permit rule
        MvcResult completed = mockMvc.perform(asyncDispatch(sseResult))
                .andExpect(status().isOk())
                .andReturn();

        String stream = completed.getResponse().getContentAsString();
        assertTrue(stream.contains("event:snapshot"));
        assertTrue(stream.contains("\"etaPhase\":\"PREPARING\""));
        assertTrue(stream.contains("\"status\":\"ACCEPTED\""));
        assertTrue(stream.contains("\"etaPhase\":\"AWAITING_RIDER\""));
        assertTrue(stream.contains("event:rider-assigned"));
        assertTrue(stream.contains("\"etaPhase\":\"TO_PICKUP\""));
        assertTrue(stream.contains("event:rider-location"));
        assertTrue(stream.contains("28.612"));
        assertTrue(stream.contains("event:rider-offline"));
        assertTrue(stream.contains("\"etaPhase\":\"RIDER_OFFLINE\""));
        assertTrue(stream.contains("28.62"));
        assertTrue(stream.contains("\"etaPhase\":\"TO_DESTINATION\""));
        assertTrue(stream.contains("\"status\":\"DELIVERED\""));
        assertTrue(stream.contains("\"etaPhase\":\"COMPLETED\""));

        // Verify rider-offline was emitted EXACTLY ONCE (no duplicate offline spam)
        assertEquals(1, countOccurrences(stream, "event:rider-offline"));
        assertTrue(stream.startsWith("id:1\nevent:snapshot\n"));
        assertTrue(stream.indexOf("event:rider-assigned") < stream.indexOf("event:rider-offline"));
        assertTrue(stream.indexOf("event:rider-offline") < stream.indexOf("\"status\":\"DELIVERED\""));
    }

    @Test
    void realJwtSecurityEnforcesLeastPrivilegeAndRejectsQueryTokensAndTamperedJwts() throws Exception {
        UUID orderId = UUID.randomUUID();
        Order order = new Order(customer.getId(), restaurant.getId(), OrderStatus.CANCELLED,
                new BigDecimal("100.00"), "10 Downing St", 28.6319, 77.2090);
        order.setId(orderId);
        order.setUpdatedAt(LocalDateTime.now());
        when(orderRepository.findById(orderId)).thenReturn(Optional.of(order));
        when(restaurantLocationRepository.findById(restaurant.getId())).thenReturn(Optional.empty());

        // Owning customer allowed
        mockMvc.perform(get("/api/orders/{id}/track", orderId)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + customerJwt))
                .andExpect(status().isOk())
                .andExpect(header().string(HttpHeaders.CONTENT_TYPE, "text/event-stream;charset=UTF-8"));

        // Admin allowed
        mockMvc.perform(get("/api/orders/{id}/track", orderId)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminJwt))
                .andExpect(status().isOk())
                .andExpect(header().string(HttpHeaders.CONTENT_TYPE, "text/event-stream;charset=UTF-8"));

        // Non-owning customer denied
        mockMvc.perform(get("/api/orders/{id}/track", orderId)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + otherCustomerJwt))
                .andExpect(status().isForbidden());

        // Restaurant and rider denied
        mockMvc.perform(get("/api/orders/{id}/track", orderId)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + restaurantJwt))
                .andExpect(status().isForbidden());
        mockMvc.perform(get("/api/orders/{id}/track", orderId)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + riderJwt))
                .andExpect(status().isForbidden());

        // Missing JWT denied
        mockMvc.perform(get("/api/orders/{id}/track", orderId))
                .andExpect(status().isUnauthorized());

        // Valid JWT in query parameter denied (must never be accepted)
        mockMvc.perform(get("/api/orders/{id}/track", orderId)
                        .param("token", customerJwt))
                .andExpect(status().isUnauthorized());

        // Tampered/invalid JWT denied
        mockMvc.perform(get("/api/orders/{id}/track", orderId)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer invalid.jwt.value"))
                .andExpect(status().isUnauthorized());
    }

    private int countOccurrences(String text, String token) {
        int count = 0;
        int idx = 0;
        while ((idx = text.indexOf(token, idx)) != -1) {
            count++;
            idx += token.length();
        }
        return count;
    }

    private AppUser user(String name, String email, UserRole role) {
        AppUser user = new AppUser(name, email, "bcrypt-hash", role);
        user.setId(UUID.randomUUID());
        return user;
    }

    private CustomUserDetails details(AppUser user) {
        return new CustomUserDetails(
                user.getId(),
                user.getEmail(),
                "bcrypt-hash",
                List.of(new SimpleGrantedAuthority("ROLE_" + user.getRole().name()))
        );
    }

    private void stubUser(AppUser user) {
        when(userDetailsService.loadUserByUsername(user.getEmail())).thenReturn(details(user));
    }

    @TestConfiguration
    @EnableTransactionManagement
    static class IntegrationTestConfig {

        @Bean
        MutableClock mutableClock() {
            return new MutableClock(START_TIME);
        }

        @Bean
        InMemoryRedisStore inMemoryRedisStore() {
            return new InMemoryRedisStore();
        }

        @Bean
        StringRedisTemplate stringRedisTemplate(InMemoryRedisStore store) {
            @SuppressWarnings("unchecked")
            GeoOperations<String, String> geoOps = mock(GeoOperations.class);
            @SuppressWarnings("unchecked")
            ValueOperations<String, String> valueOps = mock(ValueOperations.class);
            StringRedisTemplate template = mock(StringRedisTemplate.class);

            when(template.opsForGeo()).thenReturn(geoOps);
            when(template.opsForValue()).thenReturn(valueOps);

            when(geoOps.add(eq(RiderLocationServiceImpl.RIDERS_GEO_KEY), any(Point.class), any(String.class)))
                    .thenAnswer(inv -> {
                        store.geo.put(inv.getArgument(2), inv.getArgument(1));
                        return 1L;
                    });
            when(geoOps.position(eq(RiderLocationServiceImpl.RIDERS_GEO_KEY), any(String.class)))
                    .thenAnswer(inv -> {
                        Point p = store.geo.get(inv.getArgument(1));
                        return p == null ? List.of() : List.of(p);
                    });

            doAnswer(inv -> {
                store.values.put(inv.getArgument(0), inv.getArgument(1));
                return null;
            }).when(valueOps).set(any(String.class), any(String.class), any(Duration.class));
            when(valueOps.get(any(String.class)))
                    .thenAnswer(inv -> store.values.get(inv.getArgument(0)));

            return template;
        }

        @Bean
        RecordingTransactionManager transactionManager() {
            return new RecordingTransactionManager();
        }

        @Bean
        OrderRepository orderRepository() {
            return mock(OrderRepository.class);
        }

        @Bean
        OrderIdempotencyKeyRepository orderIdempotencyKeyRepository() {
            return mock(OrderIdempotencyKeyRepository.class);
        }

        @Bean
        AppUserRepository appUserRepository() {
            return mock(AppUserRepository.class);
        }

        @Bean
        RestaurantLocationRepository restaurantLocationRepository() {
            return mock(RestaurantLocationRepository.class);
        }

        @Bean
        RiderOfferRepository riderOfferRepository() {
            return mock(RiderOfferRepository.class);
        }

        @Bean
        RiderDispatchProfileRepository riderDispatchProfileRepository() {
            return mock(RiderDispatchProfileRepository.class);
        }

        @Bean
        OrderDispatchEventPublisher orderDispatchEventPublisher() {
            return mock(OrderDispatchEventPublisher.class);
        }

        @Bean
        CustomUserDetailsService customUserDetailsService() {
            return mock(CustomUserDetailsService.class);
        }

        @Bean
        JwtService jwtService(
                @org.springframework.beans.factory.annotation.Value("${app.jwt.secret}") String secret,
                @org.springframework.beans.factory.annotation.Value("${app.jwt.expiration-ms}") long expMs
        ) {
            return new JwtService(secret, expMs);
        }

        @Bean
        RiderLocationService riderLocationService(
                StringRedisTemplate redisTemplate,
                ApplicationEventPublisher eventPublisher,
                MutableClock clock
        ) {
            return new RiderLocationServiceImpl(redisTemplate, eventPublisher, clock);
        }

        @Bean
        OrderService orderService(
                OrderRepository orderRepository,
                OrderIdempotencyKeyRepository idempotencyKeyRepository,
                AppUserRepository appUserRepository,
                OrderDispatchEventPublisher dispatchEventPublisher,
                ApplicationEventPublisher applicationEventPublisher,
                RiderDispatchProfileRepository profileRepository,
                RiderOfferRepository offerRepository,
                RestaurantLocationRepository restaurantLocationRepository,
                RecordingTransactionManager txManager
        ) {
            return new OrderServiceImpl(
                    orderRepository,
                    idempotencyKeyRepository,
                    appUserRepository,
                    dispatchEventPublisher,
                    applicationEventPublisher,
                    profileRepository,
                    offerRepository,
                    restaurantLocationRepository,
                    txManager
            );
        }

        @Bean
        DispatchService dispatchService(
                OrderRepository orderRepository,
                RiderOfferRepository offerRepository,
                RiderDispatchProfileRepository profileRepository,
                RestaurantLocationRepository restaurantLocationRepository,
                RiderLocationService riderLocationService,
                OrderDispatchEventPublisher dispatchEventPublisher,
                ApplicationEventPublisher applicationEventPublisher,
                RecordingTransactionManager txManager,
                MutableClock clock
        ) {
            return new DispatchServiceImpl(
                    orderRepository,
                    offerRepository,
                    profileRepository,
                    restaurantLocationRepository,
                    riderLocationService,
                    dispatchEventPublisher,
                    applicationEventPublisher,
                    new DispatchProperties(5.0, 20, 30, 1),
                    txManager,
                    clock
            );
        }

        @Bean
        OrderTrackingService orderTrackingService(
                OrderRepository orderRepository,
                RestaurantLocationRepository restaurantLocationRepository,
                RiderLocationService riderLocationService,
                EtaCalculator etaCalculator,
                MutableClock clock
        ) {
            return new OrderTrackingServiceImpl(
                    orderRepository,
                    restaurantLocationRepository,
                    riderLocationService,
                    etaCalculator,
                    clock
            );
        }
    }

    static class InMemoryRedisStore {
        final Map<String, Point> geo = new ConcurrentHashMap<>();
        final Map<String, String> values = new ConcurrentHashMap<>();

        void clear() {
            geo.clear();
            values.clear();
        }
    }

    static class MutableClock extends Clock {
        private Instant current;

        MutableClock(Instant initial) {
            this.current = initial;
        }

        void set(Instant instant) {
            this.current = instant;
        }

        void advanceSeconds(long seconds) {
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

    static class RecordingTransactionManager extends AbstractPlatformTransactionManager {
        private final ThreadLocal<FakeTxObject> currentTx = new ThreadLocal<>();

        RecordingTransactionManager() {
            setTransactionSynchronization(SYNCHRONIZATION_ALWAYS);
        }

        @Override
        protected Object doGetTransaction() throws TransactionException {
            FakeTxObject existing = currentTx.get();
            return existing != null ? existing : new FakeTxObject();
        }

        @Override
        protected void doBegin(Object transaction, TransactionDefinition definition) throws TransactionException {
            FakeTxObject tx = (FakeTxObject) transaction;
            tx.active = true;
            currentTx.set(tx);
        }

        @Override
        protected void doCommit(DefaultTransactionStatus status) throws TransactionException {
        }

        @Override
        protected void doRollback(DefaultTransactionStatus status) throws TransactionException {
        }

        @Override
        protected void doCleanupAfterCompletion(Object transaction) {
            ((FakeTxObject) transaction).active = false;
            currentTx.remove();
        }

        @Override
        protected boolean isExistingTransaction(Object transaction) throws TransactionException {
            return ((FakeTxObject) transaction).active;
        }

        private static final class FakeTxObject {
            boolean active;
        }
    }
}
