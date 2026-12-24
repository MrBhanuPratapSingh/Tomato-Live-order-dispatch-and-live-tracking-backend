package com.tomatolive.modules.auth.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.tomatolive.modules.auth.dto.AuthResponse;
import com.tomatolive.modules.auth.dto.LoginRequest;
import com.tomatolive.modules.auth.dto.RegisterRequest;
import com.tomatolive.modules.auth.entity.AppUser;
import com.tomatolive.modules.auth.entity.UserRole;
import com.tomatolive.modules.auth.exception.EmailAlreadyExistsException;
import com.tomatolive.modules.auth.exception.InvalidCredentialsException;
import com.tomatolive.modules.auth.repository.AppUserRepository;
import com.tomatolive.modules.dispatch.config.DispatchProperties;
import com.tomatolive.modules.dispatch.entity.RiderDispatchProfile;
import com.tomatolive.modules.dispatch.repository.RiderDispatchProfileRepository;
import com.tomatolive.security.JwtService;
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

    @Mock
    private RiderDispatchProfileRepository riderDispatchProfileRepository;

    private BCryptPasswordEncoder passwordEncoder;
    private JwtService jwtService;
    private AuthServiceImpl authService;

    @BeforeEach
    void setUp() {
        passwordEncoder = new BCryptPasswordEncoder();
        PasswordService passwordService = new PasswordService(passwordEncoder);
        jwtService = new JwtService(TEST_JWT_SECRET, TEST_JWT_EXPIRATION_MS);
        DispatchProperties dispatchProperties = new DispatchProperties(5.0, 20, 30, 1);
        authService = new AuthServiceImpl(
                appUserRepository,
                riderDispatchProfileRepository,
                dispatchProperties,
                passwordService,
                jwtService
        );
    }

    private AppUser assignIdOnSave(AppUser user, UUID id) {
        user.setId(id);
        return user;
    }

    @Test
    void registerCreatesCustomerAndReturnsAuthResponseWithValidJwt() {
        RegisterRequest request = new RegisterRequest("Alice Smith", "alice@example.com", "StrongPass123!", "CUSTOMER");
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
        verifyNoInteractions(riderDispatchProfileRepository);
    }

    @Test
    void registerDefaultsToCustomerWhenRoleOmitted() {
        RegisterRequest request = new RegisterRequest("Alice Smith", "alice@example.com", "StrongPass123!", null);
        when(appUserRepository.existsByEmail("alice@example.com")).thenReturn(false);
        when(appUserRepository.saveAndFlush(any(AppUser.class)))
                .thenAnswer(invocation -> assignIdOnSave(invocation.getArgument(0), UUID.randomUUID()));

        AuthResponse response = authService.register(request);

        assertEquals(UserRole.CUSTOMER, response.getRole());
        verifyNoInteractions(riderDispatchProfileRepository);
    }

    @Test
    void registerCreatesRestaurantWithoutDispatchProfile() {
        RegisterRequest request = new RegisterRequest("Spice Hub", "spice@example.com", "StrongPass123!", "RESTAURANT");
        UUID generatedId = UUID.randomUUID();

        when(appUserRepository.existsByEmail("spice@example.com")).thenReturn(false);
        when(appUserRepository.saveAndFlush(any(AppUser.class)))
                .thenAnswer(invocation -> assignIdOnSave(invocation.getArgument(0), generatedId));

        AuthResponse response = authService.register(request);

        assertEquals(UserRole.RESTAURANT, response.getRole());
        assertEquals(UserRole.RESTAURANT.name(), jwtService.extractRole(response.getAccessToken()));
        verifyNoInteractions(riderDispatchProfileRepository);
    }

    @Test
    void registerCreatesRiderWithDispatchProfileAndRiderCanLogin() {
        String rawPassword = "RiderStrongPass123!";
        RegisterRequest request = new RegisterRequest("Ravi Kumar", "ravi@example.com", rawPassword, "rider");
        UUID generatedId = UUID.randomUUID();
        AppUser[] savedRef = new AppUser[1];

        when(appUserRepository.existsByEmail("ravi@example.com")).thenReturn(false);
        when(appUserRepository.saveAndFlush(any(AppUser.class))).thenAnswer(invocation -> {
            AppUser user = assignIdOnSave(invocation.getArgument(0), generatedId);
            savedRef[0] = user;
            return user;
        });
        when(riderDispatchProfileRepository.saveAndFlush(any(RiderDispatchProfile.class)))
                .thenAnswer(invocation -> invocation.getArgument(0));

        AuthResponse registerResponse = authService.register(request);

        assertEquals(UserRole.RIDER, registerResponse.getRole());
        assertEquals(generatedId, registerResponse.getUserId());
        assertEquals(UserRole.RIDER.name(), jwtService.extractRole(registerResponse.getAccessToken()));

        ArgumentCaptor<RiderDispatchProfile> profileCaptor = ArgumentCaptor.forClass(RiderDispatchProfile.class);
        verify(riderDispatchProfileRepository).saveAndFlush(profileCaptor.capture());
        assertEquals(generatedId, profileCaptor.getValue().getRiderId());
        assertEquals(1, profileCaptor.getValue().getMaxCapacity());
        assertEquals(0, profileCaptor.getValue().getActiveOrderCount());

        // Newly registered rider can authenticate cleanly.
        when(appUserRepository.findByEmail("ravi@example.com")).thenReturn(Optional.of(savedRef[0]));
        AuthResponse loginResponse = authService.login(new LoginRequest("ravi@example.com", rawPassword));
        assertEquals(generatedId, loginResponse.getUserId());
        assertEquals(UserRole.RIDER, loginResponse.getRole());
        assertTrue(jwtService.isTokenValid(loginResponse.getAccessToken(), savedRef[0]));
    }

    @Test
    void registerRejectsAdminAndInvalidRolesWithoutSaving() {
        String[] forbiddenRoles = {"ADMIN", "admin", "SUPERADMIN", "INVALID_ROLE", "", "   "};
        for (String role : forbiddenRoles) {
            RegisterRequest request = new RegisterRequest("Bad Actor", "bad@example.com", "StrongPass123!", role);
            IllegalArgumentException ex = assertThrows(
                    IllegalArgumentException.class,
                    () -> authService.register(request),
                    "Expected role '" + role + "' to be rejected"
            );
            assertTrue(ex.getMessage().contains("CUSTOMER, RESTAURANT, and RIDER"));
        }

        verify(appUserRepository, never()).saveAndFlush(any(AppUser.class));
        verifyNoInteractions(riderDispatchProfileRepository);
    }

    @Test
    void registerNormalizesEmailByTrimmingAndLowercasing() {
        RegisterRequest request = new RegisterRequest("  Alice Smith  ", "  Alice.Smith@Example.COM  ", "StrongPass123!", "CUSTOMER");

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
        RegisterRequest request = new RegisterRequest("Alice Smith", "  ALICE@example.com ", "StrongPass123!", "CUSTOMER");

        when(appUserRepository.existsByEmail("alice@example.com")).thenReturn(true);

        assertThrows(EmailAlreadyExistsException.class, () -> authService.register(request));
        verify(appUserRepository, never()).saveAndFlush(any(AppUser.class));
        verifyNoInteractions(riderDispatchProfileRepository);
    }

    @Test
    void registerTranslatesUniqueConstraintRaceConditionToEmailAlreadyExistsException() {
        RegisterRequest request = new RegisterRequest("Alice Smith", "alice@example.com", "StrongPass123!", "CUSTOMER");

        when(appUserRepository.existsByEmail("alice@example.com")).thenReturn(false);
        when(appUserRepository.saveAndFlush(any(AppUser.class)))
                .thenThrow(new DataIntegrityViolationException("duplicate key value violates unique constraint \"uk_app_users_email\""));

        assertThrows(EmailAlreadyExistsException.class, () -> authService.register(request));
    }

    @Test
    void registerStoresPasswordAsBcryptHashNotRawText() {
        String rawPassword = "SuperSecretPassword123!";
        RegisterRequest request = new RegisterRequest("Alice Smith", "alice@example.com", rawPassword, "CUSTOMER");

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
