package com.tomatolive.security.controller;

import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.tomatolive.common.exception.GlobalExceptionHandler;
import com.tomatolive.config.CorsConfig;
import com.tomatolive.config.SecurityConfig;
import com.tomatolive.security.CustomUserDetails;
import com.tomatolive.security.CustomUserDetailsService;
import com.tomatolive.security.JwtAuthenticationFilter;
import com.tomatolive.security.JwtService;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.userdetails.UserDetails;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

@WebMvcTest(JwtTestController.class)
@Import({SecurityConfig.class, CorsConfig.class, JwtAuthenticationFilter.class, GlobalExceptionHandler.class})
class JwtTestControllerTest {

    @Autowired
    private MockMvc mockMvc;

    @MockitoBean
    private JwtService jwtService;

    @MockitoBean
    private CustomUserDetailsService userDetailsService;

    @Test
    void authenticatedRequestReturnsOkWithUserInfo() throws Exception {
        String token = "valid-jwt-token";
        UUID userId = UUID.randomUUID();
        String email = "alice@example.com";
        String passwordHash = "bcrypt-hash-never-exposed";
        UserDetails userDetails = new CustomUserDetails(
                userId,
                email,
                passwordHash,
                List.of(new SimpleGrantedAuthority("ROLE_CUSTOMER"))
        );

        when(jwtService.extractUsername(token)).thenReturn(email);
        when(userDetailsService.loadUserByUsername(email)).thenReturn(userDetails);
        when(jwtService.isTokenValid(eq(token), eq(userDetails))).thenReturn(true);

        mockMvc.perform(get("/api/test/protected")
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.userId").value(userId.toString()))
                .andExpect(jsonPath("$.email").value(email))
                .andExpect(jsonPath("$.authorities[0]").value("ROLE_CUSTOMER"))
                .andExpect(content().string(not(containsString(passwordHash))));
    }

    @Test
    void unauthenticatedRequestReturnsUnauthorized() throws Exception {
        mockMvc.perform(get("/api/test/protected"))
                .andExpect(status().isUnauthorized());
    }
}
