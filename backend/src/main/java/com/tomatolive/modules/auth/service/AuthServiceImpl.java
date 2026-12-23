package com.tomatolive.modules.auth.service;

import com.tomatolive.modules.auth.dto.AuthResponse;
import com.tomatolive.modules.auth.dto.LoginRequest;
import com.tomatolive.modules.auth.dto.RegisterRequest;
import com.tomatolive.modules.auth.entity.AppUser;
import com.tomatolive.modules.auth.entity.UserRole;
import com.tomatolive.modules.auth.exception.EmailAlreadyExistsException;
import com.tomatolive.modules.auth.exception.InvalidCredentialsException;
import com.tomatolive.modules.auth.repository.AppUserRepository;
import com.tomatolive.security.JwtService;
import java.util.Locale;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Implementation of {@link AuthService}.
 * Public registration always assigns {@link UserRole#CUSTOMER}.
 * Both registration and login return a signed JWT access token.
 */
@Service
public class AuthServiceImpl implements AuthService {

    private static final String TOKEN_TYPE_BEARER = "Bearer";

    private final AppUserRepository appUserRepository;
    private final PasswordService passwordService;
    private final JwtService jwtService;

    public AuthServiceImpl(
            AppUserRepository appUserRepository,
            PasswordService passwordService,
            JwtService jwtService
    ) {
        this.appUserRepository = appUserRepository;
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

        String normalizedName = request.getName().trim();
        String normalizedEmail = normalizeEmail(request.getEmail());

        if (appUserRepository.existsByEmail(normalizedEmail)) {
            throw new EmailAlreadyExistsException(normalizedEmail);
        }

        String encodedPassword = passwordService.encodePassword(request.getPassword());

        // Public registration always assigns CUSTOMER; privileged roles cannot be self-assigned.
        AppUser user = new AppUser(normalizedName, normalizedEmail, encodedPassword, UserRole.CUSTOMER);

        AppUser savedUser;
        try {
            // saveAndFlush forces the INSERT inside this try/catch so unique-constraint races are caught here.
            savedUser = appUserRepository.saveAndFlush(user);
        } catch (DataIntegrityViolationException ex) {
            throw new EmailAlreadyExistsException(normalizedEmail, ex);
        }

        return buildAuthResponse(savedUser);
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
