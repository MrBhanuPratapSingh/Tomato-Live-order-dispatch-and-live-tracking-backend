package com.tomatolive.modules.rider.controller;

import static org.hamcrest.Matchers.containsString;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.tomatolive.common.exception.GlobalExceptionHandler;
import com.tomatolive.config.CorsConfig;
import com.tomatolive.config.SecurityConfig;
import com.tomatolive.modules.rider.dto.RiderLocationResponse;
import com.tomatolive.modules.rider.dto.UpdateRiderLocationRequest;
import com.tomatolive.modules.rider.service.RiderLocationService;
import com.tomatolive.security.CustomUserDetails;
import com.tomatolive.security.CustomUserDetailsService;
import com.tomatolive.security.JwtAuthenticationFilter;
import com.tomatolive.security.JwtService;
import java.time.Instant;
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

@WebMvcTest(RiderLocationController.class)
@Import({SecurityConfig.class, CorsConfig.class, JwtAuthenticationFilter.class, GlobalExceptionHandler.class})
class RiderLocationControllerTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @MockitoBean
    private RiderLocationService riderLocationService;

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
    void requestDtoDoesNotAcceptRiderIdFromBody() {
        boolean hasRiderId = Arrays.stream(UpdateRiderLocationRequest.class.getDeclaredFields())
                .anyMatch(field -> field.getName().equalsIgnoreCase("riderId"));
        assertFalse(hasRiderId);
    }

    @Test
    void riderCanUpdateOwnLocation() throws Exception {
        String token = "rider-token";
        CustomUserDetails rider = stubAuthenticatedUser(token, "rider@example.com", "ROLE_RIDER");
        Instant now = Instant.parse("2026-12-23T04:00:00Z");

        UpdateRiderLocationRequest request = new UpdateRiderLocationRequest(28.6139, 77.2090);
        RiderLocationResponse response = new RiderLocationResponse(rider.getUserId(), 28.6139, 77.2090, now, true);

        when(riderLocationService.updateLocation(eq(rider), eq(rider.getUserId()), any(UpdateRiderLocationRequest.class)))
                .thenReturn(response);

        mockMvc.perform(post("/api/riders/{id}/location", rider.getUserId())
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(request)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.riderId").value(rider.getUserId().toString()))
                .andExpect(jsonPath("$.latitude").value(28.6139))
                .andExpect(jsonPath("$.longitude").value(77.2090))
                .andExpect(jsonPath("$.lastUpdatedAt").value(now.toString()))
                .andExpect(jsonPath("$.online").value(true));

        verify(riderLocationService).updateLocation(eq(rider), eq(rider.getUserId()), any(UpdateRiderLocationRequest.class));
    }

    @Test
    void unauthenticatedRequestReturnsUnauthorized() throws Exception {
        mockMvc.perform(post("/api/riders/{id}/location", UUID.randomUUID())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"latitude\":28.6139,\"longitude\":77.2090}"))
                .andExpect(status().isUnauthorized());

        verifyNoInteractions(riderLocationService);
    }

    @ParameterizedTest
    @ValueSource(strings = {"ROLE_CUSTOMER", "ROLE_RESTAURANT", "ROLE_ADMIN"})
    void nonRiderRolesAreForbidden(String roleAuthority) throws Exception {
        String token = "token-" + roleAuthority;
        stubAuthenticatedUser(token, "user@example.com", roleAuthority);

        mockMvc.perform(post("/api/riders/{id}/location", UUID.randomUUID())
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"latitude\":28.6139,\"longitude\":77.2090}"))
                .andExpect(status().isForbidden());

        verifyNoInteractions(riderLocationService);
    }

    @Test
    void riderCannotUpdateAnotherRidersLocation() throws Exception {
        String token = "rider-token";
        CustomUserDetails rider = stubAuthenticatedUser(token, "rider@example.com", "ROLE_RIDER");
        UUID otherRiderId = UUID.randomUUID();

        when(riderLocationService.updateLocation(eq(rider), eq(otherRiderId), any(UpdateRiderLocationRequest.class)))
                .thenThrow(new AccessDeniedException("Riders can only update their own location."));

        mockMvc.perform(post("/api/riders/{id}/location", otherRiderId)
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"latitude\":28.6139,\"longitude\":77.2090}"))
                .andExpect(status().isForbidden());
    }

    @Test
    void invalidLatitudeReturnsBadRequest() throws Exception {
        String token = "rider-token";
        CustomUserDetails rider = stubAuthenticatedUser(token, "rider@example.com", "ROLE_RIDER");

        mockMvc.perform(post("/api/riders/{id}/location", rider.getUserId())
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"latitude\":95.0,\"longitude\":77.2090}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message", containsString("latitude")));

        verifyNoInteractions(riderLocationService);
    }

    @Test
    void invalidLongitudeReturnsBadRequest() throws Exception {
        String token = "rider-token";
        CustomUserDetails rider = stubAuthenticatedUser(token, "rider@example.com", "ROLE_RIDER");

        mockMvc.perform(post("/api/riders/{id}/location", rider.getUserId())
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"latitude\":28.6139,\"longitude\":-185.0}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message", containsString("longitude")));

        verifyNoInteractions(riderLocationService);
    }

    @Test
    void nullCoordinatesReturnBadRequest() throws Exception {
        String token = "rider-token";
        CustomUserDetails rider = stubAuthenticatedUser(token, "rider@example.com", "ROLE_RIDER");

        mockMvc.perform(post("/api/riders/{id}/location", rider.getUserId())
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message", containsString("latitude")))
                .andExpect(jsonPath("$.message", containsString("longitude")));

        verifyNoInteractions(riderLocationService);
    }
}
