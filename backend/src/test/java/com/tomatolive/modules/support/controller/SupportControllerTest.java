package com.tomatolive.modules.support.controller;

import static org.hamcrest.Matchers.containsString;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.tomatolive.common.exception.GlobalExceptionHandler;
import com.tomatolive.config.CorsConfig;
import com.tomatolive.config.SecurityConfig;
import com.tomatolive.modules.order.enums.OrderStatus;
import com.tomatolive.modules.order.enums.PaymentStatus;
import com.tomatolive.modules.order.exception.OrderNotFoundException;
import com.tomatolive.modules.support.dto.DelayClassification;
import com.tomatolive.modules.support.dto.GeneratedAnswer;
import com.tomatolive.modules.support.dto.SupportAskRequest;
import com.tomatolive.modules.support.dto.SupportAskResponse;
import com.tomatolive.modules.support.enums.DelayReason;
import com.tomatolive.modules.support.service.SupportService;
import com.tomatolive.modules.support.service.SupportToolService;
import com.tomatolive.modules.tracking.enums.EtaPhase;
import com.tomatolive.security.CustomUserDetails;
import com.tomatolive.security.CustomUserDetailsService;
import com.tomatolive.security.JwtAuthenticationFilter;
import com.tomatolive.security.JwtService;
import io.jsonwebtoken.JwtException;
import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

@WebMvcTest(SupportController.class)
@Import({SecurityConfig.class, CorsConfig.class, JwtAuthenticationFilter.class, GlobalExceptionHandler.class})
class SupportControllerTest {

    private static final Instant NOW = Instant.parse("2026-12-23T20:10:00Z");

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @MockitoBean
    private SupportService supportService;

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

    private SupportAskResponse sampleResponse(UUID orderId, String source) {
        return new SupportAskResponse(
                orderId,
                "Your order is currently PICKED_UP and approximately 6 minutes away.",
                OrderStatus.PICKED_UP,
                PaymentStatus.PAID,
                6,
                EtaPhase.TO_DESTINATION,
                true,
                new DelayClassification(DelayReason.ON_TRACK, "NONE", "Progressing normally.", List.of("orderStatus=PICKED_UP")),
                List.of(SupportToolService.TOOL_TRACKING_SNAPSHOT, SupportToolService.TOOL_PAYMENT_STATUS),
                source,
                NOW
        );
    }

    @Test
    void supportAskRequestDoesNotDeclareIdentityOrRoleFields() {
        boolean hasIdentity = Arrays.stream(SupportAskRequest.class.getDeclaredFields())
                .anyMatch(field -> {
                    String name = field.getName().toLowerCase();
                    return name.equals("customerid") || name.equals("userid") || name.equals("role") || name.equals("actorid");
                });
        assertFalse(hasIdentity);
    }

    @Test
    void customerCanAskWithExplicitOrderIdAndReceivesFullResponse() throws Exception {
        String token = "customer-token";
        CustomUserDetails customer = stubAuthenticatedUser(token, "customer@example.com", "ROLE_CUSTOMER");
        UUID orderId = UUID.randomUUID();
        when(supportService.ask(eq(customer), any(SupportAskRequest.class)))
                .thenReturn(sampleResponse(orderId, GeneratedAnswer.SOURCE_DETERMINISTIC));

        // Include extra spoofed identity fields to confirm they are ignored and JWT principal is passed.
        String rawJson = "{\"orderId\":\"" + orderId + "\",\"question\":\"Where is my order?\",\"customerId\":\""
                + UUID.randomUUID() + "\",\"role\":\"ADMIN\"}";

        mockMvc.perform(post("/api/support/ask")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(rawJson))
                .andExpect(status().isOk())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
                .andExpect(jsonPath("$.orderId").value(orderId.toString()))
                .andExpect(jsonPath("$.orderStatus").value("PICKED_UP"))
                .andExpect(jsonPath("$.paymentStatus").value("PAID"))
                .andExpect(jsonPath("$.etaMinutes").value(6))
                .andExpect(jsonPath("$.etaPhase").value("TO_DESTINATION"))
                .andExpect(jsonPath("$.riderOnline").value(true))
                .andExpect(jsonPath("$.delayClassification.reason").value("ON_TRACK"))
                .andExpect(jsonPath("$.toolsUsed[0]").value("get_order_tracking_snapshot"))
                .andExpect(jsonPath("$.answerSource").value("DETERMINISTIC"))
                .andExpect(jsonPath("$.answeredAt").value(NOW.toString()));

        ArgumentCaptor<SupportAskRequest> captor = ArgumentCaptor.forClass(SupportAskRequest.class);
        verify(supportService).ask(eq(customer), captor.capture());
        assertFalse(captor.getValue().getQuestion().isBlank());
    }

    @Test
    void customerCanAskWithoutOrderId() throws Exception {
        String token = "customer-token";
        CustomUserDetails customer = stubAuthenticatedUser(token, "customer@example.com", "ROLE_CUSTOMER");
        UUID latestOrderId = UUID.randomUUID();
        when(supportService.ask(eq(customer), any(SupportAskRequest.class)))
                .thenReturn(sampleResponse(latestOrderId, GeneratedAnswer.SOURCE_DETERMINISTIC));

        mockMvc.perform(post("/api/support/ask")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(new SupportAskRequest(null, "Where is my order?"))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.orderId").value(latestOrderId.toString()));
    }

    @Test
    void adminCanAskWithOrderIdAndReceivesBadRequestWithoutOrderId() throws Exception {
        String token = "admin-token";
        CustomUserDetails admin = stubAuthenticatedUser(token, "admin@example.com", "ROLE_ADMIN");
        UUID orderId = UUID.randomUUID();
        when(supportService.ask(eq(admin), any(SupportAskRequest.class)))
                .thenReturn(sampleResponse(orderId, GeneratedAnswer.SOURCE_LLM))
                .thenThrow(new IllegalArgumentException("Order ID is required for admin support requests."));

        mockMvc.perform(post("/api/support/ask")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(new SupportAskRequest(orderId, "Why is this late?"))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.orderId").value(orderId.toString()))
                .andExpect(jsonPath("$.answerSource").value("LLM"));

        mockMvc.perform(post("/api/support/ask")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(new SupportAskRequest(null, "Why is this late?"))))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.status").value(400))
                .andExpect(jsonPath("$.message").value(containsString("Order ID is required")));
    }

    @Test
    void restaurantAndRiderRolesAreDeniedWith403() throws Exception {
        String restaurantToken = "restaurant-token";
        stubAuthenticatedUser(restaurantToken, "restaurant@example.com", "ROLE_RESTAURANT");
        String riderToken = "rider-token";
        stubAuthenticatedUser(riderToken, "rider@example.com", "ROLE_RIDER");

        String body = "{\"question\":\"Where is my order?\"}";
        mockMvc.perform(post("/api/support/ask")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + restaurantToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isForbidden());

        mockMvc.perform(post("/api/support/ask")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + riderToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isForbidden());

        verifyNoInteractions(supportService);
    }

    @Test
    void unauthenticatedAndInvalidJwtRequestsReturn401() throws Exception {
        when(jwtService.extractUsername("bad-token")).thenThrow(new JwtException("Invalid signature"));
        String body = "{\"question\":\"Where is my order?\"}";

        mockMvc.perform(post("/api/support/ask")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isUnauthorized());

        mockMvc.perform(post("/api/support/ask")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer bad-token")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isUnauthorized());

        verifyNoInteractions(supportService);
    }

    @Test
    void rejectsBlankQuestionOversizedQuestionAndMalformedUuidWith400() throws Exception {
        String token = "customer-token";
        stubAuthenticatedUser(token, "customer@example.com", "ROLE_CUSTOMER");

        mockMvc.perform(post("/api/support/ask")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"question\":\"   \"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.status").value(400))
                .andExpect(jsonPath("$.message").value(containsString("question")));

        mockMvc.perform(post("/api/support/ask")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(new SupportAskRequest(null, "x".repeat(501)))))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.status").value(400))
                .andExpect(jsonPath("$.message").value(containsString("500")));

        mockMvc.perform(post("/api/support/ask")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"orderId\":\"not-a-uuid\",\"question\":\"Where is my order?\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.status").value(400));

        verifyNoInteractions(supportService);
    }

    @Test
    void returnsSafe403And404JsonErrorsForUnauthorizedAndMissingOrders() throws Exception {
        String token = "customer-token";
        CustomUserDetails customer = stubAuthenticatedUser(token, "customer@example.com", "ROLE_CUSTOMER");
        UUID orderId = UUID.randomUUID();

        when(supportService.ask(eq(customer), any(SupportAskRequest.class)))
                .thenThrow(new AccessDeniedException("You do not have permission to track this order."))
                .thenThrow(new OrderNotFoundException(orderId));

        mockMvc.perform(post("/api/support/ask")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(new SupportAskRequest(orderId, "Where is it?"))))
                .andExpect(status().isForbidden())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
                .andExpect(jsonPath("$.status").value(403))
                .andExpect(jsonPath("$.message").value("Access denied."));

        mockMvc.perform(post("/api/support/ask")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(new SupportAskRequest(orderId, "Where is it?"))))
                .andExpect(status().isNotFound())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
                .andExpect(jsonPath("$.status").value(404))
                .andExpect(jsonPath("$.message").value(containsString(orderId.toString())));
    }
}
