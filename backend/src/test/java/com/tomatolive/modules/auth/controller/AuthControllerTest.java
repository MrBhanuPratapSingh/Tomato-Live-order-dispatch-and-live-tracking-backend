package com.tomatolive.modules.auth.controller;

import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.mockito.ArgumentMatchers.any;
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
import com.tomatolive.modules.auth.dto.AuthResponse;
import com.tomatolive.modules.auth.dto.LoginRequest;
import com.tomatolive.modules.auth.dto.RegisterRequest;
import com.tomatolive.modules.auth.entity.UserRole;
import com.tomatolive.modules.auth.exception.EmailAlreadyExistsException;
import com.tomatolive.modules.auth.exception.InvalidCredentialsException;
import com.tomatolive.modules.auth.service.AuthService;
import com.tomatolive.security.CustomUserDetailsService;
import com.tomatolive.security.JwtAuthenticationFilter;
import com.tomatolive.security.JwtService;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

@WebMvcTest(AuthController.class)
@Import({SecurityConfig.class, CorsConfig.class, JwtAuthenticationFilter.class, GlobalExceptionHandler.class})
class AuthControllerTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @MockitoBean
    private AuthService authService;

    @MockitoBean
    private JwtService jwtService;

    @MockitoBean
    private CustomUserDetailsService userDetailsService;

    @Test
    void registerReturnsCreatedWithoutJwt() throws Exception {
        UUID userId = UUID.randomUUID();
        RegisterRequest request = new RegisterRequest("Alice Smith", "alice@example.com", "StrongPass123!", "CUSTOMER");
        AuthResponse response = new AuthResponse(
                "jwt-access-token",
                "Bearer",
                userId,
                "Alice Smith",
                "alice@example.com",
                UserRole.CUSTOMER
        );

        when(authService.register(any(RegisterRequest.class))).thenReturn(response);

        mockMvc.perform(post("/api/auth/register")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(request)))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.accessToken").value("jwt-access-token"))
                .andExpect(jsonPath("$.tokenType").value("Bearer"))
                .andExpect(jsonPath("$.userId").value(userId.toString()))
                .andExpect(jsonPath("$.name").value("Alice Smith"))
                .andExpect(jsonPath("$.email").value("alice@example.com"))
                .andExpect(jsonPath("$.role").value("CUSTOMER"));

        verify(authService).register(any(RegisterRequest.class));
    }

    @Test
    void registerAllowsRestaurantAndRiderRoles() throws Exception {
        UUID riderId = UUID.randomUUID();
        RegisterRequest riderRequest = new RegisterRequest("Ravi Kumar", "ravi@example.com", "StrongPass123!", "RIDER");
        when(authService.register(any(RegisterRequest.class))).thenReturn(
                new AuthResponse("rider-jwt", "Bearer", riderId, "Ravi Kumar", "ravi@example.com", UserRole.RIDER)
        );

        mockMvc.perform(post("/api/auth/register")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(riderRequest)))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.role").value("RIDER"))
                .andExpect(jsonPath("$.userId").value(riderId.toString()));

        UUID restId = UUID.randomUUID();
        RegisterRequest restRequest = new RegisterRequest("Spice Hub", "spice@example.com", "StrongPass123!", "RESTAURANT");
        when(authService.register(any(RegisterRequest.class))).thenReturn(
                new AuthResponse("rest-jwt", "Bearer", restId, "Spice Hub", "spice@example.com", UserRole.RESTAURANT)
        );

        mockMvc.perform(post("/api/auth/register")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(restRequest)))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.role").value("RESTAURANT"));
    }

    @Test
    void registerRejectsAdminRoleWithBadRequest() throws Exception {
        RegisterRequest adminRequest = new RegisterRequest("Admin Attempt", "admin@example.com", "StrongPass123!", "ADMIN");
        when(authService.register(any(RegisterRequest.class)))
                .thenThrow(new IllegalArgumentException("Invalid role. Allowed registration roles are CUSTOMER, RESTAURANT, and RIDER."));

        mockMvc.perform(post("/api/auth/register")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(adminRequest)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.status").value(400))
                .andExpect(jsonPath("$.error").value("Bad Request"))
                .andExpect(jsonPath("$.message", containsString("CUSTOMER, RESTAURANT, and RIDER")))
                .andExpect(jsonPath("$.path").value("/api/auth/register"));
    }

    @Test
    void loginReturnsOkWithAccessTokenWithoutJwt() throws Exception {
        UUID userId = UUID.randomUUID();
        LoginRequest request = new LoginRequest("alice@example.com", "StrongPass123!");
        AuthResponse response = new AuthResponse(
                "jwt-access-token",
                "Bearer",
                userId,
                "Alice Smith",
                "alice@example.com",
                UserRole.CUSTOMER
        );

        when(authService.login(any(LoginRequest.class))).thenReturn(response);

        mockMvc.perform(post("/api/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(request)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.accessToken").value("jwt-access-token"))
                .andExpect(jsonPath("$.tokenType").value("Bearer"))
                .andExpect(jsonPath("$.userId").value(userId.toString()))
                .andExpect(jsonPath("$.email").value("alice@example.com"))
                .andExpect(jsonPath("$.role").value("CUSTOMER"));

        verify(authService).login(any(LoginRequest.class));
    }

    @Test
    void registerWithDuplicateEmailReturnsConflict() throws Exception {
        RegisterRequest request = new RegisterRequest("Alice Smith", "alice@example.com", "StrongPass123!", "CUSTOMER");
        when(authService.register(any(RegisterRequest.class)))
                .thenThrow(new EmailAlreadyExistsException("alice@example.com"));

        mockMvc.perform(post("/api/auth/register")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(request)))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.timestamp").isNotEmpty())
                .andExpect(jsonPath("$.status").value(409))
                .andExpect(jsonPath("$.error").value("Conflict"))
                .andExpect(jsonPath("$.message").value("An account with email 'alice@example.com' already exists."))
                .andExpect(jsonPath("$.path").value("/api/auth/register"));
    }

    @Test
    void loginWithInvalidCredentialsReturnsUnauthorized() throws Exception {
        LoginRequest request = new LoginRequest("alice@example.com", "WrongPass123!");
        when(authService.login(any(LoginRequest.class))).thenThrow(new InvalidCredentialsException());

        mockMvc.perform(post("/api/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(request)))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.timestamp").isNotEmpty())
                .andExpect(jsonPath("$.status").value(401))
                .andExpect(jsonPath("$.error").value("Unauthorized"))
                .andExpect(jsonPath("$.message").value(InvalidCredentialsException.DEFAULT_MESSAGE))
                .andExpect(jsonPath("$.path").value("/api/auth/login"));
    }

    @Test
    void registerWithInvalidInputReturnsBadRequestWithoutLeakingPassword() throws Exception {
        String shortPassword = "secret";
        RegisterRequest invalidRequest = new RegisterRequest("", "not-an-email", shortPassword, "CUSTOMER");

        mockMvc.perform(post("/api/auth/register")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(invalidRequest)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.timestamp").isNotEmpty())
                .andExpect(jsonPath("$.status").value(400))
                .andExpect(jsonPath("$.error").value("Bad Request"))
                .andExpect(jsonPath("$.message", containsString("email")))
                .andExpect(jsonPath("$.message", containsString("name")))
                .andExpect(jsonPath("$.message", containsString("password")))
                .andExpect(jsonPath("$.path").value("/api/auth/register"))
                .andExpect(content().string(not(containsString(shortPassword))));

        verifyNoInteractions(authService);
    }

    @Test
    void unexpectedExceptionReturnsGenericInternalServerError() throws Exception {
        LoginRequest request = new LoginRequest("alice@example.com", "StrongPass123!");
        when(authService.login(any(LoginRequest.class)))
                .thenThrow(new RuntimeException("sensitive database detail"));

        mockMvc.perform(post("/api/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(request)))
                .andExpect(status().isInternalServerError())
                .andExpect(jsonPath("$.timestamp").isNotEmpty())
                .andExpect(jsonPath("$.status").value(500))
                .andExpect(jsonPath("$.error").value("Internal Server Error"))
                .andExpect(jsonPath("$.message").value("An unexpected error occurred."))
                .andExpect(jsonPath("$.path").value("/api/auth/login"))
                .andExpect(content().string(not(containsString("sensitive database detail"))));
    }
}
