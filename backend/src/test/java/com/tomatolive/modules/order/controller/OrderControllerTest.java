package com.tomatolive.modules.order.controller;

import static org.hamcrest.Matchers.containsString;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.tomatolive.common.exception.GlobalExceptionHandler;
import com.tomatolive.config.CorsConfig;
import com.tomatolive.config.SecurityConfig;
import com.tomatolive.modules.dispatch.exception.MissingRestaurantLocationException;
import com.tomatolive.modules.dispatch.exception.OrderAlreadyAssignedException;
import com.tomatolive.modules.order.dto.CreateOrderRequest;
import com.tomatolive.modules.order.dto.OrderResponse;
import com.tomatolive.modules.order.dto.RedispatchResponse;
import com.tomatolive.modules.order.dto.UpdateOrderStatusRequest;
import com.tomatolive.modules.order.enums.OrderStatus;
import com.tomatolive.modules.order.enums.PaymentStatus;
import com.tomatolive.modules.order.exception.IdempotencyConflictException;
import com.tomatolive.modules.order.exception.InvalidOrderStatusTransitionException;
import com.tomatolive.modules.order.exception.OrderConflictException;
import com.tomatolive.modules.order.exception.OrderNotFoundException;
import com.tomatolive.modules.order.exception.RestaurantNotFoundException;
import com.tomatolive.modules.order.service.OrderService;
import com.tomatolive.security.CustomUserDetails;
import com.tomatolive.security.CustomUserDetailsService;
import com.tomatolive.security.JwtAuthenticationFilter;
import com.tomatolive.security.JwtService;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.Arrays;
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
class OrderControllerTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @MockitoBean
    private OrderService orderService;

    @MockitoBean
    private JwtService jwtService;

    @MockitoBean
    private CustomUserDetailsService userDetailsService;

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

    @Test
    void createOrderRequestDoesNotAcceptCustomerIdFromRequestBody() {
        boolean hasCustomerId = Arrays.stream(CreateOrderRequest.class.getDeclaredFields())
                .anyMatch(field -> field.getName().equalsIgnoreCase("customerId"));
        assertFalse(hasCustomerId);
    }

    @Test
    void customerCanCreateOrderAndReceivesCreatedResponse() throws Exception {
        String token = "customer-token";
        CustomUserDetails customer = stubAuthenticatedUser(token, "customer@example.com", "ROLE_CUSTOMER");
        UUID restaurantId = UUID.randomUUID();
        UUID orderId = UUID.randomUUID();

        CreateOrderRequest request = new CreateOrderRequest(
                restaurantId,
                new BigDecimal("450.00"),
                "221B Baker Street",
                12.9716,
                77.5946
        );
        OrderResponse response = new OrderResponse(
                orderId,
                customer.getUserId(),
                restaurantId,
                OrderStatus.PLACED,
                PaymentStatus.PENDING,
                null,
                new BigDecimal("450.00"),
                "221B Baker Street",
                12.9716,
                77.5946,
                LocalDateTime.now()
        );

        when(orderService.createOrder(eq(customer), any(CreateOrderRequest.class), eq("idem-123")))
                .thenReturn(response);

        mockMvc.perform(post("/api/orders")
                        .header("Authorization", "Bearer " + token)
                        .header("Idempotency-Key", "idem-123")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(request)))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.id").value(orderId.toString()))
                .andExpect(jsonPath("$.orderId").value(orderId.toString()))
                .andExpect(jsonPath("$.customerId").value(customer.getUserId().toString()))
                .andExpect(jsonPath("$.restaurantId").value(restaurantId.toString()))
                .andExpect(jsonPath("$.status").value("PLACED"))
                .andExpect(jsonPath("$.paymentStatus").value("PENDING"))
                .andExpect(jsonPath("$.assignedRiderId").isEmpty())
                .andExpect(jsonPath("$.total").value(450.00))
                .andExpect(jsonPath("$.totalAmount").value(450.00));

        verify(orderService).createOrder(eq(customer), any(CreateOrderRequest.class), eq("idem-123"));
    }

    @Test
    void unauthenticatedRequestReturnsUnauthorized() throws Exception {
        CreateOrderRequest request = new CreateOrderRequest(
                UUID.randomUUID(),
                new BigDecimal("100.00"),
                "221B Baker Street",
                12.9716,
                77.5946
        );

        mockMvc.perform(post("/api/orders")
                        .header("Idempotency-Key", "idem-123")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(request)))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.status").value(401))
                .andExpect(jsonPath("$.error").value("Unauthorized"))
                .andExpect(jsonPath("$.message").value("Authentication required."))
                .andExpect(jsonPath("$.path").value("/api/orders"));

        verifyNoInteractions(orderService);
    }

    @ParameterizedTest
    @ValueSource(strings = {"ROLE_RIDER", "ROLE_RESTAURANT", "ROLE_ADMIN"})
    void nonCustomerCannotCreateOrders(String roleAuthority) throws Exception {
        String token = "non-customer-token-" + roleAuthority;
        stubAuthenticatedUser(token, "user@example.com", roleAuthority);

        CreateOrderRequest request = new CreateOrderRequest(
                UUID.randomUUID(),
                new BigDecimal("100.00"),
                "221B Baker Street",
                12.9716,
                77.5946
        );

        mockMvc.perform(post("/api/orders")
                        .header("Authorization", "Bearer " + token)
                        .header("Idempotency-Key", "idem-123")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(request)))
                .andExpect(status().isForbidden());

        verifyNoInteractions(orderService);
    }

    @Test
    void invalidAmountAndCoordinatesReturnBadRequest() throws Exception {
        String token = "customer-token";
        stubAuthenticatedUser(token, "customer@example.com", "ROLE_CUSTOMER");

        CreateOrderRequest invalidRequest = new CreateOrderRequest(
                UUID.randomUUID(),
                new BigDecimal("-5.00"),
                "221B Baker Street",
                95.0,
                -185.0
        );

        mockMvc.perform(post("/api/orders")
                        .header("Authorization", "Bearer " + token)
                        .header("Idempotency-Key", "idem-invalid")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(invalidRequest)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.status").value(400))
                .andExpect(jsonPath("$.message", containsString("totalAmount")))
                .andExpect(jsonPath("$.message", containsString("deliveryLatitude")))
                .andExpect(jsonPath("$.message", containsString("deliveryLongitude")));

        verifyNoInteractions(orderService);
    }

    @Test
    void missingIdempotencyKeyHeaderReturnsBadRequest() throws Exception {
        String token = "customer-token";
        stubAuthenticatedUser(token, "customer@example.com", "ROLE_CUSTOMER");

        CreateOrderRequest request = new CreateOrderRequest(
                UUID.randomUUID(),
                new BigDecimal("250.00"),
                "221B Baker Street",
                12.9716,
                77.5946
        );

        mockMvc.perform(post("/api/orders")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(request)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.status").value(400))
                .andExpect(jsonPath("$.message", containsString("Idempotency-Key")));

        verifyNoInteractions(orderService);
    }

    @Test
    void idempotencyConflictReturnsConflictStatus() throws Exception {
        String token = "customer-token";
        CustomUserDetails customer = stubAuthenticatedUser(token, "customer@example.com", "ROLE_CUSTOMER");
        CreateOrderRequest request = new CreateOrderRequest(
                UUID.randomUUID(),
                new BigDecimal("250.00"),
                "221B Baker Street",
                12.9716,
                77.5946
        );

        when(orderService.createOrder(eq(customer), any(CreateOrderRequest.class), eq("idem-conflict")))
                .thenThrow(new IdempotencyConflictException());

        mockMvc.perform(post("/api/orders")
                        .header("Authorization", "Bearer " + token)
                        .header("Idempotency-Key", "idem-conflict")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(request)))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.status").value(409));
    }

    @Test
    void missingRestaurantReturnsNotFoundStatus() throws Exception {
        String token = "customer-token";
        CustomUserDetails customer = stubAuthenticatedUser(token, "customer@example.com", "ROLE_CUSTOMER");
        UUID restaurantId = UUID.randomUUID();
        CreateOrderRequest request = new CreateOrderRequest(
                restaurantId,
                new BigDecimal("250.00"),
                "221B Baker Street",
                12.9716,
                77.5946
        );

        when(orderService.createOrder(eq(customer), any(CreateOrderRequest.class), eq("idem-404")))
                .thenThrow(new RestaurantNotFoundException(restaurantId));

        mockMvc.perform(post("/api/orders")
                        .header("Authorization", "Bearer " + token)
                        .header("Idempotency-Key", "idem-404")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(request)))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.status").value(404));
    }

    @Test
    void updateStatusRequestOnlyExposesStatusField() {
        assertFalse(Arrays.stream(UpdateOrderStatusRequest.class.getDeclaredFields())
                .anyMatch(field -> !field.getName().equals("status")));
    }

    @Test
    void restaurantCanUpdateOrderStatusToAccepted() throws Exception {
        String token = "restaurant-token";
        CustomUserDetails restaurant = stubAuthenticatedUser(token, "kitchen@example.com", "ROLE_RESTAURANT");
        UUID orderId = UUID.randomUUID();

        OrderResponse response = new OrderResponse(
                orderId,
                UUID.randomUUID(),
                restaurant.getUserId(),
                OrderStatus.ACCEPTED,
                PaymentStatus.PAID,
                null,
                new BigDecimal("300.00"),
                "221B Baker Street",
                12.9716,
                77.5946,
                LocalDateTime.now()
        );

        when(orderService.updateOrderStatus(eq(restaurant), eq(orderId), any(UpdateOrderStatusRequest.class)))
                .thenReturn(response);

        mockMvc.perform(post("/api/orders/{id}/status", orderId)
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"status\":\"ACCEPTED\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(orderId.toString()))
                .andExpect(jsonPath("$.orderId").value(orderId.toString()))
                .andExpect(jsonPath("$.status").value("ACCEPTED"))
                .andExpect(jsonPath("$.paymentStatus").value("PAID"))
                .andExpect(jsonPath("$.total").value(300.00))
                .andExpect(jsonPath("$.totalAmount").value(300.00));
    }

    @Test
    void unauthenticatedStatusUpdateReturnsUnauthorized() throws Exception {
        mockMvc.perform(post("/api/orders/{id}/status", UUID.randomUUID())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"status\":\"ACCEPTED\"}"))
                .andExpect(status().isUnauthorized());

        verifyNoInteractions(orderService);
    }

    @ParameterizedTest
    @ValueSource(strings = {"ROLE_CUSTOMER", "ROLE_ADMIN"})
    void customerAndAdminCannotUpdateOrderStatus(String roleAuthority) throws Exception {
        String token = "forbidden-token-" + roleAuthority;
        stubAuthenticatedUser(token, "user@example.com", roleAuthority);

        mockMvc.perform(post("/api/orders/{id}/status", UUID.randomUUID())
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"status\":\"ACCEPTED\"}"))
                .andExpect(status().isForbidden());

        verifyNoInteractions(orderService);
    }

    @Test
    void nullStatusReturnsBadRequest() throws Exception {
        String token = "restaurant-token";
        stubAuthenticatedUser(token, "kitchen@example.com", "ROLE_RESTAURANT");

        mockMvc.perform(post("/api/orders/{id}/status", UUID.randomUUID())
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.status").value(400))
                .andExpect(jsonPath("$.message", containsString("status")));

        verifyNoInteractions(orderService);
    }

    @Test
    void invalidStatusEnumStringReturnsBadRequest() throws Exception {
        String token = "restaurant-token";
        stubAuthenticatedUser(token, "kitchen@example.com", "ROLE_RESTAURANT");

        mockMvc.perform(post("/api/orders/{id}/status", UUID.randomUUID())
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"status\":\"NOT_A_REAL_STATUS\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.status").value(400));

        verifyNoInteractions(orderService);
    }

    @Test
    void invalidTransitionReturnsConflict() throws Exception {
        String token = "restaurant-token";
        CustomUserDetails restaurant = stubAuthenticatedUser(token, "kitchen@example.com", "ROLE_RESTAURANT");
        UUID orderId = UUID.randomUUID();

        when(orderService.updateOrderStatus(eq(restaurant), eq(orderId), any(UpdateOrderStatusRequest.class)))
                .thenThrow(new InvalidOrderStatusTransitionException(OrderStatus.PLACED, OrderStatus.READY));

        mockMvc.perform(post("/api/orders/{id}/status", orderId)
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"status\":\"READY\"}"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.status").value(409));
    }

    @Test
    void optimisticLockConflictReturnsConflict() throws Exception {
        String token = "restaurant-token";
        CustomUserDetails restaurant = stubAuthenticatedUser(token, "kitchen@example.com", "ROLE_RESTAURANT");
        UUID orderId = UUID.randomUUID();

        when(orderService.updateOrderStatus(eq(restaurant), eq(orderId), any(UpdateOrderStatusRequest.class)))
                .thenThrow(new OrderConflictException(new RuntimeException("stale version")));

        mockMvc.perform(post("/api/orders/{id}/status", orderId)
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"status\":\"ACCEPTED\"}"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.status").value(409));
    }

    @Test
    void authorizedCustomerCanGetOrderById() throws Exception {
        String token = "customer-token";
        CustomUserDetails customer = stubAuthenticatedUser(token, "customer@example.com", "ROLE_CUSTOMER");
        UUID orderId = UUID.fromString("ec19b18f-e2f6-4d81-8dc4-b313eaa245fe");
        UUID restaurantId = UUID.randomUUID();

        UUID assignedRiderId = UUID.randomUUID();
        OrderResponse response = new OrderResponse(
                orderId,
                customer.getUserId(),
                restaurantId,
                OrderStatus.READY,
                PaymentStatus.PAID,
                assignedRiderId,
                new BigDecimal("450.00"),
                "221B Baker Street",
                12.9716,
                77.5946,
                LocalDateTime.now()
        );

        when(orderService.getOrderById(customer, orderId)).thenReturn(response);

        mockMvc.perform(get("/api/orders/{id}", orderId)
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(orderId.toString()))
                .andExpect(jsonPath("$.orderId").value(orderId.toString()))
                .andExpect(jsonPath("$.customerId").value(customer.getUserId().toString()))
                .andExpect(jsonPath("$.restaurantId").value(restaurantId.toString()))
                .andExpect(jsonPath("$.status").value("READY"))
                .andExpect(jsonPath("$.paymentStatus").value("PAID"))
                .andExpect(jsonPath("$.assignedRiderId").value(assignedRiderId.toString()))
                .andExpect(jsonPath("$.total").value(450.00))
                .andExpect(jsonPath("$.totalAmount").value(450.00));
    }

    @Test
    void unauthenticatedGetOrderReturnsUnauthorized() throws Exception {
        mockMvc.perform(get("/api/orders/{id}", UUID.randomUUID()))
                .andExpect(status().isUnauthorized());

        verifyNoInteractions(orderService);
    }

    @Test
    void forbiddenGetOrderReturnsForbidden() throws Exception {
        String token = "customer-token";
        CustomUserDetails customer = stubAuthenticatedUser(token, "other@example.com", "ROLE_CUSTOMER");
        UUID orderId = UUID.randomUUID();

        when(orderService.getOrderById(customer, orderId))
                .thenThrow(new AccessDeniedException("You do not have permission to view this order."));

        mockMvc.perform(get("/api/orders/{id}", orderId)
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.status").value(403));
    }

    @Test
    void nonexistentOrderReturnsNotFound() throws Exception {
        String token = "customer-token";
        CustomUserDetails customer = stubAuthenticatedUser(token, "customer@example.com", "ROLE_CUSTOMER");
        UUID orderId = UUID.randomUUID();

        when(orderService.getOrderById(customer, orderId))
                .thenThrow(new OrderNotFoundException(orderId));

        mockMvc.perform(get("/api/orders/{id}", orderId)
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.status").value(404));
    }

    @Test
    void invalidUuidOnGetOrderReturnsBadRequest() throws Exception {
        String token = "customer-token";
        stubAuthenticatedUser(token, "customer@example.com", "ROLE_CUSTOMER");

        mockMvc.perform(get("/api/orders/{id}", "not-a-uuid")
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.status").value(400));

        verifyNoInteractions(orderService);
    }

    @Test
    void unmappedRouteReturnsNotFoundInsteadOfInternalServerError() throws Exception {
        String token = "customer-token";
        stubAuthenticatedUser(token, "customer@example.com", "ROLE_CUSTOMER");

        mockMvc.perform(get("/api/orders/unknown/subpath")
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.status").value(404));
    }

    @Test
    void owningRestaurantAndAdminCanRetryDispatchAndReceiveAccepted() throws Exception {
        String restToken = "rest-token";
        CustomUserDetails restaurant = stubAuthenticatedUser(restToken, "kitchen@example.com", "ROLE_RESTAURANT");
        UUID orderId = UUID.randomUUID();
        RedispatchResponse response = new RedispatchResponse(
                orderId, restaurant.getUserId(), "QUEUED", "Dispatch retry accepted.", Instant.now());

        when(orderService.retryDispatch(restaurant, orderId)).thenReturn(response);

        mockMvc.perform(post("/api/orders/{id}/dispatch", orderId)
                        .header("Authorization", "Bearer " + restToken))
                .andExpect(status().isAccepted())
                .andExpect(jsonPath("$.orderId").value(orderId.toString()))
                .andExpect(jsonPath("$.dispatchStatus").value("QUEUED"));

        String adminToken = "admin-token";
        CustomUserDetails admin = stubAuthenticatedUser(adminToken, "admin@example.com", "ROLE_ADMIN");
        when(orderService.retryDispatch(admin, orderId)).thenReturn(response);

        mockMvc.perform(post("/api/orders/{id}/dispatch", orderId)
                        .header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isAccepted());
    }

    @Test
    void unauthenticatedRetryDispatchReturnsUnauthorized() throws Exception {
        mockMvc.perform(post("/api/orders/{id}/dispatch", UUID.randomUUID()))
                .andExpect(status().isUnauthorized());

        verifyNoInteractions(orderService);
    }

    @ParameterizedTest
    @ValueSource(strings = {"ROLE_CUSTOMER", "ROLE_RIDER"})
    void customerAndRiderCannotRetryDispatch(String roleAuthority) throws Exception {
        String token = "token-" + roleAuthority;
        stubAuthenticatedUser(token, "user@example.com", roleAuthority);

        mockMvc.perform(post("/api/orders/{id}/dispatch", UUID.randomUUID())
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isForbidden());

        verifyNoInteractions(orderService);
    }

    @Test
    void retryDispatchConflictExceptionsReturnConflict() throws Exception {
        String token = "rest-token";
        CustomUserDetails restaurant = stubAuthenticatedUser(token, "kitchen@example.com", "ROLE_RESTAURANT");
        UUID missingLocOrder = UUID.randomUUID();
        UUID assignedOrder = UUID.randomUUID();
        UUID notReadyOrder = UUID.randomUUID();

        when(orderService.retryDispatch(restaurant, missingLocOrder))
                .thenThrow(new MissingRestaurantLocationException(restaurant.getUserId()));
        when(orderService.retryDispatch(restaurant, assignedOrder))
                .thenThrow(new OrderAlreadyAssignedException(assignedOrder));
        when(orderService.retryDispatch(restaurant, notReadyOrder))
                .thenThrow(new InvalidOrderStatusTransitionException("Not READY"));

        mockMvc.perform(post("/api/orders/{id}/dispatch", missingLocOrder)
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.status").value(409));
        mockMvc.perform(post("/api/orders/{id}/dispatch", assignedOrder)
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.status").value(409));
        mockMvc.perform(post("/api/orders/{id}/dispatch", notReadyOrder)
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.status").value(409));
    }

    @Test
    void statusUpdateForMissingOrderReturnsNotFound() throws Exception {
        String token = "restaurant-token";
        CustomUserDetails restaurant = stubAuthenticatedUser(token, "kitchen@example.com", "ROLE_RESTAURANT");
        UUID orderId = UUID.randomUUID();

        when(orderService.updateOrderStatus(eq(restaurant), eq(orderId), any(UpdateOrderStatusRequest.class)))
                .thenThrow(new OrderNotFoundException(orderId));

        mockMvc.perform(post("/api/orders/{id}/status", orderId)
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"status\":\"ACCEPTED\"}"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.status").value(404));
    }
}
