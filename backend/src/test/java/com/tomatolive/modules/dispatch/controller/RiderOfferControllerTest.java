package com.tomatolive.modules.dispatch.controller;

import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.tomatolive.common.exception.GlobalExceptionHandler;
import com.tomatolive.config.CorsConfig;
import com.tomatolive.config.SecurityConfig;
import com.tomatolive.modules.dispatch.dto.OfferActionResponse;
import com.tomatolive.modules.dispatch.dto.OfferSummaryDto;
import com.tomatolive.modules.dispatch.dto.RiderOffersResponse;
import com.tomatolive.modules.dispatch.enums.OfferStatus;
import com.tomatolive.modules.dispatch.exception.OfferExpiredException;
import com.tomatolive.modules.dispatch.exception.OrderAlreadyAssignedException;
import com.tomatolive.modules.dispatch.exception.RiderCapacityExceededException;
import com.tomatolive.modules.dispatch.service.DispatchService;
import com.tomatolive.security.CustomUserDetails;
import com.tomatolive.security.CustomUserDetailsService;
import com.tomatolive.security.JwtAuthenticationFilter;
import com.tomatolive.security.JwtService;
import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

@WebMvcTest(RiderOfferController.class)
@Import({SecurityConfig.class, CorsConfig.class, JwtAuthenticationFilter.class, GlobalExceptionHandler.class})
class RiderOfferControllerTest {

    @Autowired
    private MockMvc mockMvc;

    @MockitoBean
    private DispatchService dispatchService;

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
        when(jwtService.isTokenValid(token, principal)).thenReturn(true);
        return principal;
    }

    @Test
    void getOffersReturnsExactSnakeCaseContract() throws Exception {
        String token = "rider-token";
        CustomUserDetails rider = stubUser(token, "rider@example.com", "ROLE_RIDER");
        UUID offerId = UUID.randomUUID();
        UUID orderId = UUID.randomUUID();

        when(dispatchService.getPendingOffers(rider, rider.getUserId()))
                .thenReturn(new RiderOffersResponse(List.of(new OfferSummaryDto(offerId, orderId))));

        mockMvc.perform(get("/api/riders/{id}/offers", rider.getUserId())
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.offers[0].offer_id").value(offerId.toString()))
                .andExpect(jsonPath("$.offers[0].order_id").value(orderId.toString()));
    }

    @Test
    void acceptOfferReturnsOk() throws Exception {
        String token = "rider-token";
        CustomUserDetails rider = stubUser(token, "rider@example.com", "ROLE_RIDER");
        UUID offerId = UUID.randomUUID();
        UUID orderId = UUID.randomUUID();

        when(dispatchService.acceptOffer(rider, rider.getUserId(), offerId))
                .thenReturn(new OfferActionResponse(offerId, orderId, rider.getUserId(), OfferStatus.ACCEPTED, LocalDateTime.now()));

        mockMvc.perform(post("/api/riders/{id}/offers/{offerId}/accept", rider.getUserId(), offerId)
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("ACCEPTED"))
                .andExpect(jsonPath("$.orderId").value(orderId.toString()));
    }

    @Test
    void rejectOfferReturnsOk() throws Exception {
        String token = "rider-token";
        CustomUserDetails rider = stubUser(token, "rider@example.com", "ROLE_RIDER");
        UUID offerId = UUID.randomUUID();
        UUID orderId = UUID.randomUUID();

        when(dispatchService.rejectOffer(rider, rider.getUserId(), offerId))
                .thenReturn(new OfferActionResponse(offerId, orderId, rider.getUserId(), OfferStatus.REJECTED, LocalDateTime.now()));

        mockMvc.perform(post("/api/riders/{id}/offers/{offerId}/reject", rider.getUserId(), offerId)
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("REJECTED"));
    }

    @Test
    void unauthenticatedRequestsReturnUnauthorized() throws Exception {
        UUID id = UUID.randomUUID();
        UUID offerId = UUID.randomUUID();

        mockMvc.perform(get("/api/riders/{id}/offers", id))
                .andExpect(status().isUnauthorized());
        mockMvc.perform(post("/api/riders/{id}/offers/{offerId}/accept", id, offerId))
                .andExpect(status().isUnauthorized());
        mockMvc.perform(post("/api/riders/{id}/offers/{offerId}/reject", id, offerId))
                .andExpect(status().isUnauthorized());

        verifyNoInteractions(dispatchService);
    }

    @ParameterizedTest
    @ValueSource(strings = {"ROLE_CUSTOMER", "ROLE_RESTAURANT", "ROLE_ADMIN"})
    void nonRiderRolesAreForbidden(String roleAuthority) throws Exception {
        String token = "token-" + roleAuthority;
        stubUser(token, "user@example.com", roleAuthority);

        mockMvc.perform(get("/api/riders/{id}/offers", UUID.randomUUID())
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isForbidden());

        verifyNoInteractions(dispatchService);
    }

    @Test
    void riderCannotAccessAnotherRidersOffer() throws Exception {
        String token = "rider-token";
        CustomUserDetails rider = stubUser(token, "rider@example.com", "ROLE_RIDER");
        UUID otherRiderId = UUID.randomUUID();
        UUID offerId = UUID.randomUUID();

        when(dispatchService.acceptOffer(rider, otherRiderId, offerId))
                .thenThrow(new AccessDeniedException("Riders can only access their own offers."));

        mockMvc.perform(post("/api/riders/{id}/offers/{offerId}/accept", otherRiderId, offerId)
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isForbidden());
    }

    @Test
    void conflictExceptionsReturnHttpConflict() throws Exception {
        String token = "rider-token";
        CustomUserDetails rider = stubUser(token, "rider@example.com", "ROLE_RIDER");
        UUID offer1 = UUID.randomUUID();
        UUID offer2 = UUID.randomUUID();
        UUID offer3 = UUID.randomUUID();

        when(dispatchService.acceptOffer(rider, rider.getUserId(), offer1))
                .thenThrow(new OfferExpiredException(offer1));
        when(dispatchService.acceptOffer(rider, rider.getUserId(), offer2))
                .thenThrow(new OrderAlreadyAssignedException(UUID.randomUUID()));
        when(dispatchService.acceptOffer(rider, rider.getUserId(), offer3))
                .thenThrow(new RiderCapacityExceededException(rider.getUserId()));

        mockMvc.perform(post("/api/riders/{id}/offers/{offerId}/accept", rider.getUserId(), offer1)
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isConflict());
        mockMvc.perform(post("/api/riders/{id}/offers/{offerId}/accept", rider.getUserId(), offer2)
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isConflict());
        mockMvc.perform(post("/api/riders/{id}/offers/{offerId}/accept", rider.getUserId(), offer3)
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isConflict());
    }
}
