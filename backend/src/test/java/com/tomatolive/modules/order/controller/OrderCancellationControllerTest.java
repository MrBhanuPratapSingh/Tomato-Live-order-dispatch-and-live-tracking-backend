package com.tomatolive.modules.order.controller;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.tomatolive.common.exception.GlobalExceptionHandler;
import com.tomatolive.config.CorsConfig;
import com.tomatolive.config.SecurityConfig;
import com.tomatolive.modules.order.dto.CancelOrderRequest;
import com.tomatolive.modules.order.dto.CancelOrderResponse;
import com.tomatolive.modules.order.enums.OrderStatus;
import com.tomatolive.modules.order.enums.PaymentStatus;
import com.tomatolive.modules.order.exception.InvalidOrderStatusTransitionException;
import com.tomatolive.modules.order.exception.OrderConflictException;
import com.tomatolive.modules.order.exception.OrderNotFoundException;
import com.tomatolive.modules.order.service.OrderService;
import com.tomatolive.security.CustomUserDetails;
import com.tomatolive.security.CustomUserDetailsService;
import com.tomatolive.security.JwtAuthenticationFilter;
import com.tomatolive.security.JwtService;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

@WebMvcTest(OrderController.class)
@Import({SecurityConfig.class, CorsConfig.class, JwtAuthenticationFilter.class, GlobalExceptionHandler.class})
class OrderCancellationControllerTest {

    @Autowired
    private MockMvc mockMvc;

    @MockitoBean
    private OrderService orderService;

    @MockitoBean
    private JwtService jwtService;

    @MockitoBean
    private CustomUserDetailsService userDetailsService;

    private CustomUserDetails stubUser(String token, String email, String roleAuthority) {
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

    @ParameterizedTest
    @ValueSource(strings = {"ROLE_CUSTOMER", "ROLE_RESTAURANT", "ROLE_ADMIN"})
    void allowedRolesCanCancelOrderWithOptionalEmptyBody(String role) throws Exception {
        String token = "token-" + role;
        CustomUserDetails actor = stubUser(token, role.toLowerCase() + "@example.com", role);
        UUID orderId = UUID.randomUUID();

        CancelOrderResponse response = new CancelOrderResponse(
                orderId,
                OrderStatus.CANCELLED,
                PaymentStatus.PENDING,
                null,
                false,
                0,
                false,
                false,
                "Order cancelled successfully.",
                Instant.parse("2026-12-24T12:00:00Z")
        );
        when(orderService.cancelOrder(eq(actor), eq(orderId), isNull())).thenReturn(response);

        mockMvc.perform(post("/api/orders/" + orderId + "/cancel")
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.orderId").value(orderId.toString()))
                .andExpect(jsonPath("$.status").value("CANCELLED"))
                .andExpect(jsonPath("$.paymentStatus").value("PENDING"))
                .andExpect(jsonPath("$.alreadyCancelled").value(false))
                .andExpect(jsonPath("$.refundRequired").value(false));

        verify(orderService).cancelOrder(eq(actor), eq(orderId), isNull());
    }

    @Test
    void acceptsReasonBodyAndReturnsRefundPendingDetails() throws Exception {
        String token = "customer-token";
        CustomUserDetails customer = stubUser(token, "customer@example.com", "ROLE_CUSTOMER");
        UUID orderId = UUID.randomUUID();

        CancelOrderResponse response = new CancelOrderResponse(
                orderId,
                OrderStatus.CANCELLED,
                PaymentStatus.REFUND_PENDING,
                null,
                false,
                0,
                false,
                true,
                "Order cancelled. Payment refund is pending manual or provider processing and has not been completed.",
                Instant.parse("2026-12-24T12:00:00Z")
        );
        when(orderService.cancelOrder(eq(customer), eq(orderId), any(CancelOrderRequest.class)))
                .thenReturn(response);

        mockMvc.perform(post("/api/orders/" + orderId + "/cancel")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"reason\":\"Ordered by mistake\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.paymentStatus").value("REFUND_PENDING"))
                .andExpect(jsonPath("$.refundRequired").value(true));
    }

    @Test
    void riderIsForbiddenFromCancellingOrder() throws Exception {
        String token = "rider-token";
        stubUser(token, "rider@example.com", "ROLE_RIDER");

        mockMvc.perform(post("/api/orders/" + UUID.randomUUID() + "/cancel")
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isForbidden());

        verifyNoInteractions(orderService);
    }

    @Test
    void unauthenticatedRequestReturnsUnauthorized() throws Exception {
        mockMvc.perform(post("/api/orders/" + UUID.randomUUID() + "/cancel"))
                .andExpect(status().isUnauthorized());

        verifyNoInteractions(orderService);
    }

    @Test
    void invalidUuidAndOverlongReasonReturnBadRequest() throws Exception {
        String token = "customer-token";
        stubUser(token, "customer@example.com", "ROLE_CUSTOMER");

        mockMvc.perform(post("/api/orders/not-a-uuid/cancel")
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isBadRequest());

        String longReason = "a".repeat(501);
        mockMvc.perform(post("/api/orders/" + UUID.randomUUID() + "/cancel")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"reason\":\"" + longReason + "\"}"))
                .andExpect(status().isBadRequest());

        verifyNoInteractions(orderService);
    }

    @Test
    void serviceExceptionsMapToConsistentHttpStatuses() throws Exception {
        String token = "admin-token";
        CustomUserDetails admin = stubUser(token, "admin@example.com", "ROLE_ADMIN");
        UUID orderId = UUID.randomUUID();

        when(orderService.cancelOrder(eq(admin), eq(orderId), isNull()))
                .thenThrow(new OrderNotFoundException(orderId));
        mockMvc.perform(post("/api/orders/" + orderId + "/cancel")
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isNotFound());

        when(orderService.cancelOrder(eq(admin), eq(orderId), isNull()))
                .thenThrow(new AccessDeniedException("Forbidden"));
        mockMvc.perform(post("/api/orders/" + orderId + "/cancel")
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isForbidden());

        when(orderService.cancelOrder(eq(admin), eq(orderId), isNull()))
                .thenThrow(new InvalidOrderStatusTransitionException(OrderStatus.DELIVERED, OrderStatus.CANCELLED));
        mockMvc.perform(post("/api/orders/" + orderId + "/cancel")
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isConflict());

        when(orderService.cancelOrder(eq(admin), eq(orderId), isNull()))
                .thenThrow(new OrderConflictException(new RuntimeException("optimistic conflict")));
        mockMvc.perform(post("/api/orders/" + orderId + "/cancel")
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isConflict());
    }
}
