package com.tomatolive.modules.auth.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.tomatolive.modules.auth.dto.AuthResponse;
import com.tomatolive.modules.auth.dto.LoginRequest;
import com.tomatolive.modules.auth.dto.RegisterRequest;
import com.tomatolive.modules.auth.entity.AppUser;
import com.tomatolive.modules.auth.entity.UserRole;
import com.tomatolive.modules.auth.exception.EmailAlreadyExistsException;
import com.tomatolive.modules.auth.exception.InvalidCredentialsException;
import com.tomatolive.modules.auth.repository.AppUserRepository;
import com.tomatolive.security.JwtService;
import java.util.Arrays;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;

@ExtendWith(MockitoExtension.class)
class AuthServiceImplTest {

    private static final String TEST_JWT_SECRET = "test-only-signing-key-that-is-longer-than-32-bytes";
    private static final long TEST_JWT_EXPIRATION_MS = 3_600_000L;

    @Mock
    private AppUserRepository appUserRepository;

    private BCryptPasswordEncoder passwordEncoder;
    private JwtService jwtService;
    private AuthServiceImpl authService;

    @BeforeEach
    void setUp() {
        passwordEncoder = new BCryptPasswordEncoder();
        PasswordService passwordService = new PasswordService(passwordEncoder);
        jwtService = new JwtService(TEST_JWT_SECRET, TEST_JWT_EXPIRATION_MS);
        authService = new AuthServiceImpl(appUserRepository, passwordService, jwtService);
    }

    private AppUser assignIdOnSave(AppUser user, UUID id) {
        user.setId(id);
        return user;
    }

    @Test
    void registerCreatesCustomerAndReturnsAuthResponseWithValidJwt() {
        RegisterRequest request = new RegisterRequest("Alice Smith", "alice@example.com", "StrongPass123!");
        UUID generatedId = UUID.randomUUID();

        when(appUserRepository.existsByEmail("alice@example.com")).thenReturn(false);
        when(appUserRepository.saveAndFlush(any(AppUser.class)))
                .thenAnswer(invocation -> assignIdOnSave(invocation.getArgument(0), generatedId));

        AuthResponse response = authService.register(request);

        assertNotNull(response);
        assertNotNull(response.getAccessToken());
        assertEquals("Bearer", response.getTokenType());
        assertEquals(generatedId, response.getUserId());
        assertEquals("Alice Smith", response.getName());
        assertEquals("alice@example.com", response.getEmail());
        assertEquals(UserRole.CUSTOMER, response.getRole());

        assertEquals("alice@example.com", jwtService.extractUsername(response.getAccessToken()));
        assertEquals(generatedId.toString(), jwtService.extractUserId(response.getAccessToken()));
        assertEquals(UserRole.CUSTOMER.name(), jwtService.extractRole(response.getAccessToken()));
    }

    @Test
    void registerNormalizesEmailByTrimmingAndLowercasing() {
        RegisterRequest request = new RegisterRequest("  Alice Smith  ", "  Alice.Smith@Example.COM  ", "StrongPass123!");

        when(appUserRepository.existsByEmail("alice.smith@example.com")).thenReturn(false);
        when(appUserRepository.saveAndFlush(any(AppUser.class)))
                .thenAnswer(invocation -> assignIdOnSave(invocation.getArgument(0), UUID.randomUUID()));

        AuthResponse response = authService.register(request);

        ArgumentCaptor<AppUser> userCaptor = ArgumentCaptor.forClass(AppUser.class);
        verify(appUserRepository).existsByEmail("alice.smith@example.com");
        verify(appUserRepository).saveAndFlush(userCaptor.capture());

        assertEquals("Alice Smith", userCaptor.getValue().getName());
        assertEquals("alice.smith@example.com", userCaptor.getValue().getEmail());
        assertEquals("alice.smith@example.com", response.getEmail());
    }

    @Test
    void registerRejectsDuplicateEmailBeforeSaving() {
        RegisterRequest request = new RegisterRequest("Alice Smith", "  ALICE@example.com ", "StrongPass123!");

        when(appUserRepository.existsByEmail("alice@example.com")).thenReturn(true);

        assertThrows(EmailAlreadyExistsException.class, () -> authService.register(request));
        verify(appUserRepository, never()).saveAndFlush(any(AppUser.class));
    }

    @Test
    void registerTranslatesUniqueConstraintRaceConditionToEmailAlreadyExistsException() {
        RegisterRequest request = new RegisterRequest("Alice Smith", "alice@example.com", "StrongPass123!");

        when(appUserRepository.existsByEmail("alice@example.com")).thenReturn(false);
        when(appUserRepository.saveAndFlush(any(AppUser.class)))
                .thenThrow(new DataIntegrityViolationException("duplicate key value violates unique constraint \"uk_app_users_email\""));

        assertThrows(EmailAlreadyExistsException.class, () -> authService.register(request));
    }

    @Test
    void registerStoresPasswordAsBcryptHashNotRawText() {
        String rawPassword = "SuperSecretPassword123!";
        RegisterRequest request = new RegisterRequest("Alice Smith", "alice@example.com", rawPassword);

        when(appUserRepository.existsByEmail("alice@example.com")).thenReturn(false);
        when(appUserRepository.saveAndFlush(any(AppUser.class)))
                .thenAnswer(invocation -> assignIdOnSave(invocation.getArgument(0), UUID.randomUUID()));

        authService.register(request);

        ArgumentCaptor<AppUser> userCaptor = ArgumentCaptor.forClass(AppUser.class);
        verify(appUserRepository).saveAndFlush(userCaptor.capture());

        String storedPassword = userCaptor.getValue().getPassword();
        assertNotNull(storedPassword);
        assertNotEquals(rawPassword, storedPassword);
        assertTrue(storedPassword.startsWith("$2"));
        assertTrue(passwordEncoder.matches(rawPassword, storedPassword));
    }

    @Test
    void registerAlwaysAssignsCustomerRoleAndCannotAcceptAdminRole() {
        boolean hasRoleField = Arrays.stream(RegisterRequest.class.getDeclaredFields())
                .anyMatch(field -> field.getName().equalsIgnoreCase("role"));
        assertEquals(false, hasRoleField, "RegisterRequest must not accept a role from public input");

        RegisterRequest request = new RegisterRequest("ADMIN", "admin@example.com", "StrongPass123!");
        when(appUserRepository.existsByEmail("admin@example.com")).thenReturn(false);
        when(appUserRepository.saveAndFlush(any(AppUser.class)))
                .thenAnswer(invocation -> assignIdOnSave(invocation.getArgument(0), UUID.randomUUID()));

        AuthResponse response = authService.register(request);

        ArgumentCaptor<AppUser> userCaptor = ArgumentCaptor.forClass(AppUser.class);
        verify(appUserRepository).saveAndFlush(userCaptor.capture());

        assertEquals(UserRole.CUSTOMER, userCaptor.getValue().getRole());
        assertEquals(UserRole.CUSTOMER, response.getRole());
    }

    @Test
    void registerRejectsNullRequest() {
        assertThrows(IllegalArgumentException.class, () -> authService.register(null));
    }

    @Test
    void loginReturnsAuthResponseWithValidJwt() {
        UUID userId = UUID.randomUUID();
        String rawPassword = "StrongPass123!";
        AppUser existingUser = new AppUser(
                "Alice Smith",
                "alice@example.com",
                passwordEncoder.encode(rawPassword),
                UserRole.CUSTOMER
        );
        existingUser.setId(userId);

        when(appUserRepository.findByEmail("alice@example.com")).thenReturn(Optional.of(existingUser));

        AuthResponse response = authService.login(new LoginRequest("alice@example.com", rawPassword));

        assertNotNull(response);
        assertNotNull(response.getAccessToken());
        assertEquals("Bearer", response.getTokenType());
        assertEquals(userId, response.getUserId());
        assertEquals("Alice Smith", response.getName());
        assertEquals("alice@example.com", response.getEmail());
        assertEquals(UserRole.CUSTOMER, response.getRole());

        assertTrue(jwtService.isTokenValid(response.getAccessToken(), existingUser));
        assertEquals(userId.toString(), jwtService.extractUserId(response.getAccessToken()));
        assertEquals(UserRole.CUSTOMER.name(), jwtService.extractRole(response.getAccessToken()));
    }

    @Test
    void loginNormalizesEmailBeforeLookup() {
        String rawPassword = "StrongPass123!";
        AppUser existingUser = new AppUser(
                "Alice Smith",
                "alice.smith@example.com",
                passwordEncoder.encode(rawPassword),
                UserRole.CUSTOMER
        );
        existingUser.setId(UUID.randomUUID());

        when(appUserRepository.findByEmail("alice.smith@example.com")).thenReturn(Optional.of(existingUser));

        AuthResponse response = authService.login(new LoginRequest("  Alice.Smith@Example.COM  ", rawPassword));

        verify(appUserRepository).findByEmail("alice.smith@example.com");
        assertEquals("alice.smith@example.com", response.getEmail());
    }

    @Test
    void loginRejectsIncorrectPasswordWithGenericException() {
        AppUser existingUser = new AppUser(
                "Alice Smith",
                "alice@example.com",
                passwordEncoder.encode("CorrectPassword123!"),
                UserRole.CUSTOMER
        );
        existingUser.setId(UUID.randomUUID());

        when(appUserRepository.findByEmail("alice@example.com")).thenReturn(Optional.of(existingUser));

        InvalidCredentialsException ex = assertThrows(
                InvalidCredentialsException.class,
                () -> authService.login(new LoginRequest("alice@example.com", "WrongPassword123!"))
        );
        assertEquals(InvalidCredentialsException.DEFAULT_MESSAGE, ex.getMessage());
    }

    @Test
    void loginRejectsUnknownEmailWithGenericException() {
        when(appUserRepository.findByEmail("unknown@example.com")).thenReturn(Optional.empty());

        InvalidCredentialsException ex = assertThrows(
                InvalidCredentialsException.class,
                () -> authService.login(new LoginRequest("unknown@example.com", "AnyPassword123!"))
        );
        assertEquals(InvalidCredentialsException.DEFAULT_MESSAGE, ex.getMessage());
    }

    @Test
    void loginUsesSameGenericErrorForUnknownEmailAndIncorrectPassword() {
        AppUser existingUser = new AppUser(
                "Alice Smith",
                "alice@example.com",
                passwordEncoder.encode("CorrectPassword123!"),
                UserRole.CUSTOMER
        );
        existingUser.setId(UUID.randomUUID());

        when(appUserRepository.findByEmail("unknown@example.com")).thenReturn(Optional.empty());
        when(appUserRepository.findByEmail("alice@example.com")).thenReturn(Optional.of(existingUser));

        InvalidCredentialsException unknownEmailEx = assertThrows(
                InvalidCredentialsException.class,
                () -> authService.login(new LoginRequest("unknown@example.com", "SomePass123!"))
        );
        InvalidCredentialsException wrongPasswordEx = assertThrows(
                InvalidCredentialsException.class,
                () -> authService.login(new LoginRequest("alice@example.com", "WrongPass123!"))
        );

        assertEquals(unknownEmailEx.getClass(), wrongPasswordEx.getClass());
        assertEquals(unknownEmailEx.getMessage(), wrongPasswordEx.getMessage());
    }

    @Test
    void loginRejectsNullRequest() {
        assertThrows(IllegalArgumentException.class, () -> authService.login(null));
    }
}
