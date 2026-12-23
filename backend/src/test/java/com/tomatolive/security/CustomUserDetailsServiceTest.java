package com.tomatolive.security;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.tomatolive.modules.auth.entity.AppUser;
import com.tomatolive.modules.auth.entity.UserRole;
import com.tomatolive.modules.auth.repository.AppUserRepository;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.security.core.userdetails.UserDetails;
import org.springframework.security.core.userdetails.UsernameNotFoundException;

@ExtendWith(MockitoExtension.class)
class CustomUserDetailsServiceTest {

    @Mock
    private AppUserRepository appUserRepository;

    private CustomUserDetailsService userDetailsService;

    @BeforeEach
    void setUp() {
        userDetailsService = new CustomUserDetailsService(appUserRepository);
    }

    @Test
    void loadUserByUsernameReturnsUserDetailsWithNormalizedLookup() {
        AppUser appUser = new AppUser("Alice Smith", "alice@example.com", "bcrypt-hash", UserRole.CUSTOMER);
        appUser.setId(UUID.randomUUID());

        when(appUserRepository.findByEmail("alice@example.com")).thenReturn(Optional.of(appUser));

        UserDetails details = userDetailsService.loadUserByUsername("  ALICE@example.com ");

        verify(appUserRepository).findByEmail("alice@example.com");
        CustomUserDetails customDetails = assertInstanceOf(CustomUserDetails.class, details);
        assertEquals(appUser.getId(), customDetails.getUserId());
        assertEquals("alice@example.com", customDetails.getUsername());
        assertEquals("bcrypt-hash", customDetails.getPassword());
        assertTrue(customDetails.getAuthorities().stream()
                .anyMatch(authority -> authority.getAuthority().equals("ROLE_CUSTOMER")));
    }

    @ParameterizedTest
    @EnumSource(UserRole.class)
    void mapsAllApplicationRolesWithRolePrefix(UserRole role) {
        AppUser appUser = new AppUser("Test User", "user@example.com", "bcrypt-hash", role);
        appUser.setId(UUID.randomUUID());

        when(appUserRepository.findByEmail("user@example.com")).thenReturn(Optional.of(appUser));

        UserDetails details = userDetailsService.loadUserByUsername("user@example.com");

        CustomUserDetails customDetails = assertInstanceOf(CustomUserDetails.class, details);
        assertEquals(appUser.getId(), customDetails.getUserId());
        assertEquals(1, customDetails.getAuthorities().size());
        String authority = customDetails.getAuthorities().iterator().next().getAuthority();
        assertEquals("ROLE_" + role.name(), authority);
    }

    @Test
    void loadUserByUsernameThrowsWhenUserDoesNotExist() {
        when(appUserRepository.findByEmail("missing@example.com")).thenReturn(Optional.empty());

        assertThrows(
                UsernameNotFoundException.class,
                () -> userDetailsService.loadUserByUsername("missing@example.com")
        );
    }
}
