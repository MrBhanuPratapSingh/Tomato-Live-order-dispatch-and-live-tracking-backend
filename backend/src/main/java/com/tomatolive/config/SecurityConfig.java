package com.tomatolive.config;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.tomatolive.common.dto.ApiErrorResponse;
import com.tomatolive.security.JwtAuthenticationFilter;
import jakarta.servlet.DispatcherType;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.security.config.Customizer;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;

/**
 * Stateless Spring Security configuration using JWT Bearer authentication.
 * Permits auth registration/login, health, and OpenAPI documentation routes;
 * all other endpoints require a valid JWT.
 */
@Configuration
@EnableWebSecurity
@EnableMethodSecurity
public class SecurityConfig {

    private final JwtAuthenticationFilter jwtAuthenticationFilter;

    public SecurityConfig(JwtAuthenticationFilter jwtAuthenticationFilter) {
        this.jwtAuthenticationFilter = jwtAuthenticationFilter;
    }

    @Bean
    public SecurityFilterChain securityFilterChain(
            HttpSecurity http,
            ObjectMapper objectMapper,
            @Value("${app.eval.enabled:false}") boolean evalEnabled
    ) throws Exception {
        http
                .cors(Customizer.withDefaults())
                .csrf(AbstractHttpConfigurer::disable)
                .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .authorizeHttpRequests(auth -> {
                        // Allow internal async completion dispatches after the initial REQUEST was already authenticated/authorized.
                        auth.dispatcherTypeMatchers(DispatcherType.ASYNC).permitAll()
                        .requestMatchers(
                                "/api/auth/register",
                                "/api/auth/login",
                                "/api/health",
                                "/actuator/health",
                                "/actuator/health/**",
                                "/docs",
                                "/docs/**",
                                "/swagger-ui.html",
                                "/swagger-ui/**",
                                "/v3/api-docs/**"
                        ).permitAll()
                        .requestMatchers(HttpMethod.POST, "/api/orders").hasRole("CUSTOMER")
                        // Webhook authenticates via mandatory HMAC-SHA256 signature verification (enforced in webhook step).
                        .requestMatchers(HttpMethod.POST, "/api/payments/webhook").permitAll()
                        .requestMatchers(HttpMethod.GET, "/api/orders/*/track").hasAnyRole("CUSTOMER", "ADMIN")
                        .requestMatchers(HttpMethod.POST, "/api/support/ask").hasAnyRole("CUSTOMER", "ADMIN")
                        .requestMatchers(HttpMethod.POST, "/api/orders/*/status").hasAnyRole("RESTAURANT", "RIDER")
                        .requestMatchers(HttpMethod.POST, "/api/orders/*/dispatch").hasAnyRole("RESTAURANT", "ADMIN")
                        .requestMatchers(HttpMethod.POST, "/api/orders/*/cancel").hasAnyRole("CUSTOMER", "RESTAURANT", "ADMIN")
                        .requestMatchers(HttpMethod.POST, "/api/riders/*/location").hasRole("RIDER")
                        .requestMatchers(HttpMethod.GET, "/api/riders/*/offers").hasRole("RIDER")
                        .requestMatchers(HttpMethod.POST, "/api/riders/*/offers/*/accept").hasRole("RIDER")
                        .requestMatchers(HttpMethod.POST, "/api/riders/*/offers/*/reject").hasRole("RIDER")
                        .requestMatchers(HttpMethod.GET, "/api/restaurants").hasAnyRole("CUSTOMER", "RESTAURANT", "RIDER", "ADMIN")
                        .requestMatchers(HttpMethod.PUT, "/api/restaurants/*/location").hasRole("RESTAURANT");
                        if (evalEnabled) {
                            auth.requestMatchers(HttpMethod.POST, "/api/eval/actors").permitAll();
                        }
                        auth.anyRequest().authenticated();
                })
                .httpBasic(AbstractHttpConfigurer::disable)
                .formLogin(AbstractHttpConfigurer::disable)
                .exceptionHandling(ex -> ex
                        .authenticationEntryPoint((request, response, authException) -> {
                            if (response.isCommitted()) {
                                return;
                            }
                            response.setStatus(HttpStatus.UNAUTHORIZED.value());
                            response.setCharacterEncoding(StandardCharsets.UTF_8.name());
                            response.setContentType(MediaType.APPLICATION_JSON_VALUE);
                            ApiErrorResponse errorBody = new ApiErrorResponse(
                                    Instant.now(),
                                    HttpStatus.UNAUTHORIZED.value(),
                                    HttpStatus.UNAUTHORIZED.getReasonPhrase(),
                                    "Authentication required.",
                                    request.getRequestURI()
                            );
                            objectMapper.writeValue(response.getWriter(), errorBody);
                        })
                        .accessDeniedHandler((request, response, accessDeniedException) -> {
                            if (response.isCommitted()) {
                                return;
                            }
                            response.setStatus(HttpStatus.FORBIDDEN.value());
                            response.setCharacterEncoding(StandardCharsets.UTF_8.name());
                            response.setContentType(MediaType.APPLICATION_JSON_VALUE);
                            ApiErrorResponse errorBody = new ApiErrorResponse(
                                    Instant.now(),
                                    HttpStatus.FORBIDDEN.value(),
                                    HttpStatus.FORBIDDEN.getReasonPhrase(),
                                    "Access denied.",
                                    request.getRequestURI()
                            );
                            objectMapper.writeValue(response.getWriter(), errorBody);
                        })
                )
                .addFilterBefore(jwtAuthenticationFilter, UsernamePasswordAuthenticationFilter.class);

        return http.build();
    }

    @Bean
    public PasswordEncoder passwordEncoder() {
        return new BCryptPasswordEncoder();
    }
}
