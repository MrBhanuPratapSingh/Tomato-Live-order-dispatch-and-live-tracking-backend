package com.tomatolive.modules.tracking.controller;

import static org.hamcrest.Matchers.containsString;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.asyncDispatch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.request;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.tomatolive.common.exception.GlobalExceptionHandler;
import com.tomatolive.config.CorsConfig;
import com.tomatolive.config.SecurityConfig;
import com.tomatolive.modules.order.enums.OrderStatus;
import com.tomatolive.modules.order.exception.OrderNotFoundException;
import com.tomatolive.modules.rider.service.RiderLocationService;
import com.tomatolive.modules.tracking.config.TrackingProperties;
import com.tomatolive.modules.tracking.dto.EtaInfoDto;
import com.tomatolive.modules.tracking.dto.LocationPointDto;
import com.tomatolive.modules.tracking.dto.OrderTrackingSnapshot;
import com.tomatolive.modules.tracking.dto.RiderCoordinateDto;
import com.tomatolive.modules.tracking.enums.EtaPhase;
import com.tomatolive.modules.tracking.event.OrderStatusChangedEvent;
import com.tomatolive.modules.tracking.service.EtaCalculator;
import com.tomatolive.modules.tracking.service.OrderTrackingHub;
import com.tomatolive.modules.tracking.service.OrderTrackingService;
import com.tomatolive.security.CustomUserDetails;
import com.tomatolive.security.CustomUserDetailsService;
import com.tomatolive.security.JwtAuthenticationFilter;
import com.tomatolive.security.JwtService;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

@WebMvcTest(OrderTrackingController.class)
@Import({
        SecurityConfig.class,
        CorsConfig.class,
        JwtAuthenticationFilter.class,
        GlobalExceptionHandler.class,
        TrackingProperties.class,
        EtaCalculator.class,
        OrderTrackingHub.class
})
@TestPropertySource(properties = {
        "app.tracking.sse-timeout-ms=30000"
})
class OrderTrackingControllerTest {

    private static final Instant NOW = Instant.parse("2026-12-23T18:30:00Z");

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private OrderTrackingHub orderTrackingHub;

    @MockitoBean
    private OrderTrackingService orderTrackingService;

    @MockitoBean
    private RiderLocationService riderLocationService;

    @MockitoBean
    private JwtService jwtService;

    @MockitoBean
    private CustomUserDetailsService userDetailsService;

    @BeforeEach
    void ensureHubClean() {
        assertEquals(0, orderTrackingHub.getActiveOrderCount());
        assertEquals(0, orderTrackingHub.getActiveSubscriptionCount());
    }

    private CustomUserDetails stubAuthenticatedUser(String token, String email, String roleAuthority) {
        CustomUserDetails principal = new CustomUserDetails(
                UUID.randomUUID(),
                email,
                "bcrypt-hash",
                List.of(new SimpleGrantedAuthority(roleAuthority))
        );
        when(jwtService.extractUsername(token)).thenReturn(email);
        when(userDetailsService.loadUserByUsername(email)).thenReturn(principal);
        when(jwtService.isTokenValid(eq(token), eq(principal))).thenReturn(true);
        return principal;
    }

    private OrderTrackingSnapshot activeSnapshot(UUID orderId, OrderStatus status) {
        UUID riderId = UUID.randomUUID();
        return new OrderTrackingSnapshot(
                orderId,
                status,
                riderId,
                true,
                new RiderCoordinateDto(28.6200, 77.2090, NOW),
                new LocationPointDto(28.6139, 77.2090),
                new LocationPointDto(28.6319, 77.2090),
                new EtaInfoDto(5, 1.55, EtaPhase.TO_DESTINATION, EtaCalculator.METHOD_HAVERSINE),
                NOW,
                NOW,
                0L
        );
    }

    @Test
    void owningCustomerReceivesSseHeadersInitialSnapshotAndCleansUpOnCompletion() throws Exception {
        String token = "customer-token";
        CustomUserDetails customer = stubAuthenticatedUser(token, "customer@example.com", "ROLE_CUSTOMER");
        UUID orderId = UUID.randomUUID();
        when(orderTrackingService.getTrackingSnapshot(customer, orderId))
                .thenReturn(activeSnapshot(orderId, OrderStatus.PICKED_UP));

        MvcResult mvcResult = mockMvc.perform(get("/api/orders/{id}/track", orderId)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                        .accept(MediaType.TEXT_EVENT_STREAM))
                .andExpect(request().asyncStarted())
                .andExpect(status().isOk())
                .andExpect(header().string(HttpHeaders.CONTENT_TYPE, "text/event-stream;charset=UTF-8"))
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-cache"))
                .andExpect(header().string("X-Accel-Buffering", "no"))
                .andReturn();

        assertEquals(1, orderTrackingHub.getActiveOrderCount());
        assertEquals(1, orderTrackingHub.getActiveSubscriptionCount());
        assertEquals(30000L, mvcResult.getRequest().getAsyncContext().getTimeout());

        // Complete stream via terminal status event and confirm cleanup.
        orderTrackingHub.onOrderStatusChanged(new OrderStatusChangedEvent(orderId, OrderStatus.DELIVERED, NOW.plusSeconds(5)));

        assertEquals(0, orderTrackingHub.getActiveOrderCount());
        assertEquals(0, orderTrackingHub.getActiveSubscriptionCount());

        MvcResult dispatched = mockMvc.perform(asyncDispatch(mvcResult))
                .andExpect(status().isOk())
                .andExpect(header().string(HttpHeaders.CONTENT_TYPE, "text/event-stream;charset=UTF-8"))
                .andReturn();

        String body = dispatched.getResponse().getContentAsString();
        assertTrue(body.contains("event:snapshot"));
        assertTrue(body.contains("\"orderId\":\"" + orderId + "\""));
        assertTrue(body.contains("\"etaPhase\":\"TO_DESTINATION\""));
        assertTrue(body.contains("event:order-status"));
        assertTrue(body.contains("\"status\":\"DELIVERED\""));
    }

    @Test
    void adminCanTrackOrderAndTerminalOrderCompletesImmediately() throws Exception {
        String token = "admin-token";
        CustomUserDetails admin = stubAuthenticatedUser(token, "admin@example.com", "ROLE_ADMIN");
        UUID orderId = UUID.randomUUID();
        OrderTrackingSnapshot delivered = new OrderTrackingSnapshot(
                orderId,
                OrderStatus.DELIVERED,
                UUID.randomUUID(),
                false,
                null,
                new LocationPointDto(28.6139, 77.2090),
                new LocationPointDto(28.6319, 77.2090),
                new EtaInfoDto(0, 0.0, EtaPhase.COMPLETED, null),
                NOW,
                NOW,
                0L
        );
        when(orderTrackingService.getTrackingSnapshot(admin, orderId)).thenReturn(delivered);

        MvcResult mvcResult = mockMvc.perform(get("/api/orders/{id}/track", orderId)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(header().string(HttpHeaders.CONTENT_TYPE, "text/event-stream;charset=UTF-8"))
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-cache"))
                .andExpect(header().string("X-Accel-Buffering", "no"))
                .andReturn();

        assertEquals(0, orderTrackingHub.getActiveOrderCount());
        assertEquals(0, orderTrackingHub.getActiveSubscriptionCount());

        String body = mvcResult.getResponse().getContentAsString();
        assertTrue(body.contains("event:snapshot"));
        assertTrue(body.contains("\"status\":\"DELIVERED\""));
        assertTrue(body.contains("\"etaPhase\":\"COMPLETED\""));
    }

    @Test
    void disconnectViaAsyncCompleteCleansUpHubSubscription() throws Exception {
        String token = "customer-token";
        CustomUserDetails customer = stubAuthenticatedUser(token, "customer@example.com", "ROLE_CUSTOMER");
        UUID orderId = UUID.randomUUID();
        when(orderTrackingService.getTrackingSnapshot(customer, orderId))
                .thenReturn(activeSnapshot(orderId, OrderStatus.READY));

        MvcResult mvcResult = mockMvc.perform(get("/api/orders/{id}/track", orderId)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token))
                .andExpect(request().asyncStarted())
                .andExpect(status().isOk())
                .andReturn();

        assertEquals(1, orderTrackingHub.getActiveSubscriptionCount());

        mvcResult.getRequest().getAsyncContext().complete();

        assertEquals(0, orderTrackingHub.getActiveOrderCount());
        assertEquals(0, orderTrackingHub.getActiveSubscriptionCount());
    }

    @Test
    void nonOwningCustomerReceivesForbiddenJsonError() throws Exception {
        String token = "other-customer-token";
        CustomUserDetails otherCustomer = stubAuthenticatedUser(token, "other@example.com", "ROLE_CUSTOMER");
        UUID orderId = UUID.randomUUID();
        when(orderTrackingService.getTrackingSnapshot(otherCustomer, orderId))
                .thenThrow(new AccessDeniedException("You do not have permission to track this order."));

        mockMvc.perform(get("/api/orders/{id}/track", orderId)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token))
                .andExpect(status().isForbidden())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
                .andExpect(jsonPath("$.status").value(403))
                .andExpect(jsonPath("$.message").value("Access denied."));

        assertEquals(0, orderTrackingHub.getActiveSubscriptionCount());
    }

    @Test
    void restaurantAndRiderRolesReceiveForbiddenWithoutCallingService() throws Exception {
        String restaurantToken = "restaurant-token";
        stubAuthenticatedUser(restaurantToken, "restaurant@example.com", "ROLE_RESTAURANT");
        String riderToken = "rider-token";
        stubAuthenticatedUser(riderToken, "rider@example.com", "ROLE_RIDER");
        UUID orderId = UUID.randomUUID();

        mockMvc.perform(get("/api/orders/{id}/track", orderId)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + restaurantToken))
                .andExpect(status().isForbidden())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
                .andExpect(jsonPath("$.status").value(403))
                .andExpect(jsonPath("$.error").value("Forbidden"))
                .andExpect(jsonPath("$.message").value("Access denied."))
                .andExpect(jsonPath("$.path").value("/api/orders/" + orderId + "/track"));

        mockMvc.perform(get("/api/orders/{id}/track", orderId)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + riderToken))
                .andExpect(status().isForbidden())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
                .andExpect(jsonPath("$.status").value(403))
                .andExpect(jsonPath("$.error").value("Forbidden"))
                .andExpect(jsonPath("$.message").value("Access denied."))
                .andExpect(jsonPath("$.path").value("/api/orders/" + orderId + "/track"));

        verifyNoInteractions(orderTrackingService);
        assertEquals(0, orderTrackingHub.getActiveSubscriptionCount());
    }

    @Test
    void unauthenticatedAndQueryTokenRequestsReceiveUnauthorized() throws Exception {
        UUID orderId = UUID.randomUUID();

        mockMvc.perform(get("/api/orders/{id}/track", orderId))
                .andExpect(status().isUnauthorized());

        mockMvc.perform(get("/api/orders/{id}/track", orderId)
                        .param("token", "should-never-be-accepted"))
                .andExpect(status().isUnauthorized());

        verifyNoInteractions(orderTrackingService);
    }

    @Test
    void missingOrderReturnsNotFoundJsonError() throws Exception {
        String token = "customer-token";
        CustomUserDetails customer = stubAuthenticatedUser(token, "customer@example.com", "ROLE_CUSTOMER");
        UUID orderId = UUID.randomUUID();
        when(orderTrackingService.getTrackingSnapshot(customer, orderId))
                .thenThrow(new OrderNotFoundException(orderId));

        mockMvc.perform(get("/api/orders/{id}/track", orderId)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token))
                .andExpect(status().isNotFound())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
                .andExpect(jsonPath("$.status").value(404))
                .andExpect(jsonPath("$.message").value(containsString(orderId.toString())));

        verify(orderTrackingService).getTrackingSnapshot(customer, orderId);
        assertEquals(0, orderTrackingHub.getActiveSubscriptionCount());
    }

    @Test
    void invalidUuidReturnsBadRequestJsonError() throws Exception {
        String token = "customer-token";
        stubAuthenticatedUser(token, "customer@example.com", "ROLE_CUSTOMER");

        mockMvc.perform(get("/api/orders/{id}/track", "not-a-valid-uuid")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token))
                .andExpect(status().isBadRequest())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
                .andExpect(jsonPath("$.status").value(400))
                .andExpect(jsonPath("$.message").value(containsString("id")));

        verifyNoInteractions(orderTrackingService);
    }
}
