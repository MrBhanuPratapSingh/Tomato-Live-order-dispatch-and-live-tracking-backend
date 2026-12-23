package com.tomatolive.modules.restaurant.controller;

import static org.hamcrest.Matchers.containsString;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.tomatolive.common.exception.GlobalExceptionHandler;
import com.tomatolive.config.CorsConfig;
import com.tomatolive.config.SecurityConfig;
import com.tomatolive.modules.restaurant.dto.RestaurantLocationResponse;
import com.tomatolive.modules.restaurant.dto.UpdateRestaurantLocationRequest;
import com.tomatolive.modules.restaurant.service.RestaurantLocationService;
import com.tomatolive.security.CustomUserDetails;
import com.tomatolive.security.CustomUserDetailsService;
import com.tomatolive.security.JwtAuthenticationFilter;
import com.tomatolive.security.JwtService;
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

@WebMvcTest(RestaurantLocationController.class)
@Import({SecurityConfig.class, CorsConfig.class, JwtAuthenticationFilter.class, GlobalExceptionHandler.class})
class RestaurantLocationControllerTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @MockitoBean
    private RestaurantLocationService restaurantLocationService;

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
    void requestDtoDoesNotExposeRestaurantId() {
        boolean hasRestaurantId = Arrays.stream(UpdateRestaurantLocationRequest.class.getDeclaredFields())
                .anyMatch(field -> field.getName().equalsIgnoreCase("restaurantId"));
        assertFalse(hasRestaurantId);
    }

    @Test
    void restaurantCanUpsertOwnLocation() throws Exception {
        String token = "restaurant-token";
        CustomUserDetails restaurant = stubUser(token, "kitchen@example.com", "ROLE_RESTAURANT");
        UpdateRestaurantLocationRequest request = new UpdateRestaurantLocationRequest(28.5355, 77.3910);
        RestaurantLocationResponse response = new RestaurantLocationResponse(
                restaurant.getUserId(),
                28.5355,
                77.3910,
                LocalDateTime.now()
        );

        when(restaurantLocationService.upsertLocation(eq(restaurant), eq(restaurant.getUserId()), any(UpdateRestaurantLocationRequest.class)))
                .thenReturn(response);

        mockMvc.perform(put("/api/restaurants/{id}/location", restaurant.getUserId())
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(request)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.restaurantId").value(restaurant.getUserId().toString()))
                .andExpect(jsonPath("$.latitude").value(28.5355))
                .andExpect(jsonPath("$.longitude").value(77.3910));
    }

    @Test
    void unauthenticatedRequestReturnsUnauthorized() throws Exception {
        mockMvc.perform(put("/api/restaurants/{id}/location", UUID.randomUUID())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"latitude\":28.5355,\"longitude\":77.3910}"))
                .andExpect(status().isUnauthorized());

        verifyNoInteractions(restaurantLocationService);
    }

    @ParameterizedTest
    @ValueSource(strings = {"ROLE_CUSTOMER", "ROLE_RIDER", "ROLE_ADMIN"})
    void nonRestaurantRolesAreForbidden(String roleAuthority) throws Exception {
        String token = "token-" + roleAuthority;
        stubUser(token, "user@example.com", roleAuthority);

        mockMvc.perform(put("/api/restaurants/{id}/location", UUID.randomUUID())
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"latitude\":28.5355,\"longitude\":77.3910}"))
                .andExpect(status().isForbidden());

        verifyNoInteractions(restaurantLocationService);
    }

    @Test
    void restaurantCannotUpdateAnotherRestaurantsLocation() throws Exception {
        String token = "restaurant-token";
        CustomUserDetails restaurant = stubUser(token, "kitchen@example.com", "ROLE_RESTAURANT");
        UUID otherRestaurantId = UUID.randomUUID();

        when(restaurantLocationService.upsertLocation(eq(restaurant), eq(otherRestaurantId), any(UpdateRestaurantLocationRequest.class)))
                .thenThrow(new AccessDeniedException("Restaurants can only update their own location."));

        mockMvc.perform(put("/api/restaurants/{id}/location", otherRestaurantId)
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"latitude\":28.5355,\"longitude\":77.3910}"))
                .andExpect(status().isForbidden());
    }

    @Test
    void invalidCoordinatesReturnBadRequest() throws Exception {
        String token = "restaurant-token";
        CustomUserDetails restaurant = stubUser(token, "kitchen@example.com", "ROLE_RESTAURANT");

        mockMvc.perform(put("/api/restaurants/{id}/location", restaurant.getUserId())
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"latitude\":95.0,\"longitude\":-185.0}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message", containsString("latitude")))
                .andExpect(jsonPath("$.message", containsString("longitude")));

        verifyNoInteractions(restaurantLocationService);
    }
}
