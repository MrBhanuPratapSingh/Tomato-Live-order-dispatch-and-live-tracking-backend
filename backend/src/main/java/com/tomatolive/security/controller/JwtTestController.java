package com.tomatolive.security.controller;

import com.tomatolive.security.CustomUserDetails;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.util.List;
import java.util.UUID;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Temporary controller for verifying JWT-protected endpoint access.
 */
@RestController
@RequestMapping("/api/test")
@Tag(name = "JWT Test", description = "Temporary endpoint to verify JWT authentication")
public class JwtTestController {

    @GetMapping("/protected")
    @Operation(summary = "Verify JWT authentication (temporary)")
    public ResponseEntity<ProtectedUserResponse> protectedEndpoint(Authentication authentication) {
        UUID userId = null;
        if (authentication.getPrincipal() instanceof CustomUserDetails customUserDetails) {
            userId = customUserDetails.getUserId();
        }
        String email = authentication.getName();
        List<String> authorities = authentication.getAuthorities().stream()
                .map(GrantedAuthority::getAuthority)
                .toList();

        return ResponseEntity.ok(new ProtectedUserResponse(userId, email, authorities));
    }

    public record ProtectedUserResponse(
            UUID userId,
            String email,
            List<String> authorities
    ) {
    }
}
