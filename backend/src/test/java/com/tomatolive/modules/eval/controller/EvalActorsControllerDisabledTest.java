package com.tomatolive.modules.eval.controller;

import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.tomatolive.common.exception.GlobalExceptionHandler;
import com.tomatolive.config.CorsConfig;
import com.tomatolive.config.SecurityConfig;
import com.tomatolive.modules.eval.service.EvalActorsService;
import com.tomatolive.security.CustomUserDetails;
import com.tomatolive.security.CustomUserDetailsService;
import com.tomatolive.security.JwtAuthenticationFilter;
import com.tomatolive.security.JwtService;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.context.ApplicationContext;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

// Explicitly set app.eval.enabled=false so the test stays deterministic even if local .env/env sets EVAL_ENABLED=true.
@WebMvcTest(value = EvalActorsController.class, properties = "app.eval.enabled=false")
@Import({SecurityConfig.class, CorsConfig.class, JwtAuthenticationFilter.class, GlobalExceptionHandler.class})
class EvalActorsControllerDisabledTest {

    private static final String VALID_BODY = """
            {
              "riders": 1,
              "restaurants": 1,
              "customers": 1,
              "near": {"lat": 28.6315, "lng": 77.2167},
              "rider_capacity": 2
            }
            """;

    @Autowired
    private ApplicationContext applicationContext;

    @Autowired
    private MockMvc mockMvc;

    @MockitoBean
    private EvalActorsService evalActorsService;

    @MockitoBean
    private JwtService jwtService;

    @MockitoBean
    private CustomUserDetailsService userDetailsService;

    @Test
    void controllerBeanIsNotRegisteredByDefault() {
        assertTrue(applicationContext.getBeansOfType(EvalActorsController.class).isEmpty());
    }

    @Test
    void unauthenticatedPostIsRejectedWhenEvalDisabled() throws Exception {
        mockMvc.perform(post("/api/eval/actors")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(VALID_BODY))
                .andExpect(status().isUnauthorized());

        verifyNoInteractions(evalActorsService);
    }

    @Test
    void authenticatedPostReturnsNotFoundWhenEvalDisabled() throws Exception {
        String token = "valid-admin-token";
        CustomUserDetails admin = new CustomUserDetails(
                UUID.randomUUID(),
                "admin@example.com",
                "bcrypt-hash",
                List.of(new SimpleGrantedAuthority("ROLE_ADMIN"))
        );
        when(jwtService.extractUsername(token)).thenReturn(admin.getUsername());
        when(userDetailsService.loadUserByUsername(admin.getUsername())).thenReturn(admin);
        when(jwtService.isTokenValid(eq(token), eq(admin))).thenReturn(true);

        mockMvc.perform(post("/api/eval/actors")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(VALID_BODY))
                .andExpect(status().isNotFound());

        verifyNoInteractions(evalActorsService);
    }
}
