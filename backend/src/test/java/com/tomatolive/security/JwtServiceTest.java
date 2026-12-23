package com.tomatolive.security;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tomatolive.modules.auth.entity.AppUser;
import com.tomatolive.modules.auth.entity.UserRole;
import io.jsonwebtoken.ExpiredJwtException;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.security.Keys;
import io.jsonwebtoken.security.SignatureException;
import java.nio.charset.StandardCharsets;
import java.util.Date;
import java.util.UUID;
import javax.crypto.SecretKey;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class JwtServiceTest {

    private static final String TEST_SECRET = "test-only-signing-key-that-is-longer-than-32-bytes";
    private static final String OTHER_SECRET = "different-signing-key-that-is-longer-than-32-bytes";
    private static final long EXPIRATION_MS = 3_600_000L;

    private JwtService jwtService;
    private AppUser user;

    @BeforeEach
    void setUp() {
        jwtService = new JwtService(TEST_SECRET, EXPIRATION_MS);
        user = new AppUser("Alice Smith", "alice@example.com", "hashed-password", UserRole.CUSTOMER);
        user.setId(UUID.randomUUID());
    }

    @Test
    void generateTokenCreatesThreePartSignedJwt() {
        String token = jwtService.generateToken(user);

        assertNotNull(token);
        assertEquals(3, token.split("\\.").length);
    }

    @Test
    void extractUsernameReturnsUserEmail() {
        String token = jwtService.generateToken(user);

        assertEquals(user.getEmail(), jwtService.extractUsername(token));
    }

    @Test
    void tokenContainsExpectedUserIdAndRoleClaims() {
        String token = jwtService.generateToken(user);

        assertEquals(user.getId().toString(), jwtService.extractUserId(token));
        assertEquals(UserRole.CUSTOMER.name(), jwtService.extractRole(token));
    }

    @Test
    void isTokenValidAcceptsValidTokenForMatchingUser() {
        String token = jwtService.generateToken(user);

        assertTrue(jwtService.isTokenValid(token, user));
        assertFalse(jwtService.isTokenExpired(token));
    }

    @Test
    void isTokenValidRejectsTokenForDifferentUser() {
        String token = jwtService.generateToken(user);

        AppUser otherUser = new AppUser("Bob", "bob@example.com", "hashed-password", UserRole.CUSTOMER);
        otherUser.setId(UUID.randomUUID());

        assertFalse(jwtService.isTokenValid(token, otherUser));
    }

    @Test
    void expiredTokenIsRejectedSafely() {
        SecretKey key = Keys.hmacShaKeyFor(TEST_SECRET.getBytes(StandardCharsets.UTF_8));
        Date issuedAt = new Date(System.currentTimeMillis() - 120_000L);
        Date expiredAt = new Date(System.currentTimeMillis() - 60_000L);

        String expiredToken = Jwts.builder()
                .subject(user.getEmail())
                .claim(JwtService.CLAIM_USER_ID, user.getId().toString())
                .claim(JwtService.CLAIM_ROLE, user.getRole().name())
                .issuedAt(issuedAt)
                .expiration(expiredAt)
                .signWith(key, Jwts.SIG.HS256)
                .compact();

        assertTrue(jwtService.isTokenExpired(expiredToken));
        assertFalse(jwtService.isTokenValid(expiredToken, user));
        assertThrows(ExpiredJwtException.class, () -> jwtService.extractUsername(expiredToken));
    }

    @Test
    void invalidSignatureTokenIsRejectedSafely() {
        SecretKey wrongKey = Keys.hmacShaKeyFor(OTHER_SECRET.getBytes(StandardCharsets.UTF_8));
        Date issuedAt = new Date();
        Date expiration = new Date(issuedAt.getTime() + EXPIRATION_MS);

        String forgedToken = Jwts.builder()
                .subject(user.getEmail())
                .claim(JwtService.CLAIM_USER_ID, user.getId().toString())
                .claim(JwtService.CLAIM_ROLE, user.getRole().name())
                .issuedAt(issuedAt)
                .expiration(expiration)
                .signWith(wrongKey, Jwts.SIG.HS256)
                .compact();

        assertFalse(jwtService.isTokenValid(forgedToken, user));
        assertTrue(jwtService.isTokenExpired(forgedToken));
        assertThrows(SignatureException.class, () -> jwtService.extractUsername(forgedToken));
    }

    @Test
    void malformedTokenIsRejectedSafely() {
        assertFalse(jwtService.isTokenValid("not-a-valid-jwt", user));
        assertTrue(jwtService.isTokenExpired("not-a-valid-jwt"));
    }

    @Test
    void constructorRejectsShortSecretWithoutExposingIt() {
        String shortSecret = "too-short";
        IllegalStateException ex = assertThrows(
                IllegalStateException.class,
                () -> new JwtService(shortSecret, EXPIRATION_MS)
        );
        assertFalse(ex.getMessage().contains(shortSecret));
    }
}
