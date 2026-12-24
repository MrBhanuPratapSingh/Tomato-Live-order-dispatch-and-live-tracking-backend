package com.tomatolive.modules.auth.service;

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
import java.util.EnumSet;
import java.util.Locale;
import java.util.Set;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Implementation of {@link AuthService}.
 * Public registration allows only {@link UserRole#CUSTOMER}, {@link UserRole#RESTAURANT},
 * and {@link UserRole#RIDER}; {@link UserRole#ADMIN} and invalid roles are strictly rejected.
 * Newly registered riders receive an initialized {@link RiderDispatchProfile} in the same transaction.
 * Both registration and login return a signed JWT access token.
 */
@Service
public class AuthServiceImpl implements AuthService {

    private static final String TOKEN_TYPE_BEARER = "Bearer";
    private static final Set<UserRole> ALLOWED_REGISTRATION_ROLES =
            EnumSet.of(UserRole.CUSTOMER, UserRole.RESTAURANT, UserRole.RIDER);
    private static final String INVALID_ROLE_MESSAGE =
            "Invalid role. Allowed registration roles are CUSTOMER, RESTAURANT, and RIDER.";

    private final AppUserRepository appUserRepository;
    private final RiderDispatchProfileRepository riderDispatchProfileRepository;
    private final DispatchProperties dispatchProperties;
    private final PasswordService passwordService;
    private final JwtService jwtService;

    public AuthServiceImpl(
            AppUserRepository appUserRepository,
            RiderDispatchProfileRepository riderDispatchProfileRepository,
            DispatchProperties dispatchProperties,
            PasswordService passwordService,
            JwtService jwtService
    ) {
        this.appUserRepository = appUserRepository;
        this.riderDispatchProfileRepository = riderDispatchProfileRepository;
        this.dispatchProperties = dispatchProperties;
        this.passwordService = passwordService;
        this.jwtService = jwtService;
    }

    @Override
    @Transactional
    public AuthResponse register(RegisterRequest request) {
        if (request == null) {
            throw new IllegalArgumentException("Registration request must not be null.");
        }
        if (request.getName() == null || request.getEmail() == null || request.getPassword() == null) {
            throw new IllegalArgumentException("Name, email, and password must not be null.");
        }

        UserRole role = resolveRegistrationRole(request.getRole());
        String normalizedName = request.getName().trim();
        String normalizedEmail = normalizeEmail(request.getEmail());

        if (appUserRepository.existsByEmail(normalizedEmail)) {
            throw new EmailAlreadyExistsException(normalizedEmail);
        }

        String encodedPassword = passwordService.encodePassword(request.getPassword());
        AppUser user = new AppUser(normalizedName, normalizedEmail, encodedPassword, role);

        AppUser savedUser;
        try {
            // saveAndFlush forces the INSERT inside this try/catch so unique-constraint races are caught here.
            savedUser = appUserRepository.saveAndFlush(user);
        } catch (DataIntegrityViolationException ex) {
            throw new EmailAlreadyExistsException(normalizedEmail, ex);
        }

        if (role == UserRole.RIDER) {
            riderDispatchProfileRepository.saveAndFlush(
                    new RiderDispatchProfile(savedUser.getId(), dispatchProperties.getDefaultRiderCapacity(), 0)
            );
        }

        return buildAuthResponse(savedUser);
    }

    private UserRole resolveRegistrationRole(String rawRole) {
        if (rawRole == null) {
            return UserRole.CUSTOMER;
        }
        String normalized = rawRole.trim().toUpperCase(Locale.ROOT);
        if (normalized.isEmpty()) {
            throw new IllegalArgumentException(INVALID_ROLE_MESSAGE);
        }
        UserRole parsed;
        try {
            parsed = UserRole.valueOf(normalized);
        } catch (IllegalArgumentException ex) {
            throw new IllegalArgumentException(INVALID_ROLE_MESSAGE);
        }
        if (!ALLOWED_REGISTRATION_ROLES.contains(parsed)) {
            throw new IllegalArgumentException(INVALID_ROLE_MESSAGE);
        }
        return parsed;
    }

    @Override
    @Transactional(readOnly = true)
    public AuthResponse login(LoginRequest request) {
        if (request == null) {
            throw new IllegalArgumentException("Login request must not be null.");
        }
        if (request.getEmail() == null || request.getPassword() == null) {
            throw new IllegalArgumentException("Email and password must not be null.");
        }

        String normalizedEmail = normalizeEmail(request.getEmail());

        AppUser user = appUserRepository.findByEmail(normalizedEmail)
                .orElseThrow(InvalidCredentialsException::new);

        if (!passwordService.matches(request.getPassword(), user.getPassword())) {
            throw new InvalidCredentialsException();
        }

        return buildAuthResponse(user);
    }

    private String normalizeEmail(String email) {
        return email.trim().toLowerCase(Locale.ROOT);
    }

    private AuthResponse buildAuthResponse(AppUser user) {
        String accessToken = jwtService.generateToken(user);
        return new AuthResponse(
                accessToken,
                TOKEN_TYPE_BEARER,
                user.getId(),
                user.getName(),
                user.getEmail(),
                user.getRole()
        );
    }
}
