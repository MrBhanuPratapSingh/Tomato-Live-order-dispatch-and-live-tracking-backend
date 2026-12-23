package com.tomatolive.modules.eval.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.tomatolive.modules.auth.entity.AppUser;
import com.tomatolive.modules.auth.entity.UserRole;
import com.tomatolive.modules.auth.repository.AppUserRepository;
import com.tomatolive.modules.auth.service.PasswordService;
import com.tomatolive.modules.dispatch.entity.RiderDispatchProfile;
import com.tomatolive.modules.dispatch.repository.RiderDispatchProfileRepository;
import com.tomatolive.modules.eval.dto.EvalActorsRequest;
import com.tomatolive.modules.eval.dto.EvalActorsRequest.NearLocation;
import com.tomatolive.modules.eval.dto.EvalActorsResponse;
import com.tomatolive.modules.restaurant.dto.UpdateRestaurantLocationRequest;
import com.tomatolive.modules.restaurant.service.RestaurantLocationService;
import com.tomatolive.modules.rider.dto.UpdateRiderLocationRequest;
import com.tomatolive.modules.rider.service.RiderLocationService;
import com.tomatolive.modules.rider.service.RiderLocationServiceImpl;
import com.tomatolive.security.CustomUserDetails;
import com.tomatolive.security.JwtService;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.redis.core.GeoOperations;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;

@ExtendWith(MockitoExtension.class)
class EvalActorsServiceImplTest {

    // Test-only HS256 signing key (never used outside unit tests).
    private static final String TEST_JWT_SECRET = "eval-unit-test-only-hs256-secret-key-32bytes!";

    @Mock
    private AppUserRepository appUserRepository;

    @Mock
    private RiderDispatchProfileRepository riderDispatchProfileRepository;

    @Mock
    private RiderLocationService riderLocationService;

    @Mock
    private RestaurantLocationService restaurantLocationService;

    @Mock
    private StringRedisTemplate stringRedisTemplate;

    @Mock
    private GeoOperations<String, String> geoOperations;

    private PasswordService passwordService;
    private JwtService jwtService;
    private EvalActorsServiceImpl service;

    @BeforeEach
    void setUp() {
        passwordService = new PasswordService(new BCryptPasswordEncoder(4));
        jwtService = new JwtService(TEST_JWT_SECRET, 3_600_000L);
        lenient().when(stringRedisTemplate.opsForGeo()).thenReturn(geoOperations);
        lenient().when(appUserRepository.saveAndFlush(any(AppUser.class))).thenAnswer(invocation -> {
            AppUser user = invocation.getArgument(0);
            if (user.getId() == null) {
                user.setId(UUID.randomUUID());
            }
            return user;
        });
        lenient().when(riderDispatchProfileRepository.saveAndFlush(any(RiderDispatchProfile.class)))
                .thenAnswer(invocation -> invocation.getArgument(0));

        service = new EvalActorsServiceImpl(
                appUserRepository,
                riderDispatchProfileRepository,
                passwordService,
                jwtService,
                riderLocationService,
                restaurantLocationService,
                stringRedisTemplate
        );
    }

    @Test
    void provisionsRidersRestaurantsAndCustomersWithValidJwtsCapacityAndLocations() {
        EvalActorsRequest request = new EvalActorsRequest(2, 1, 1, new NearLocation(28.6315, 77.2167), 2);

        EvalActorsResponse response = service.provisionActors(request);

        assertEquals(2, response.riders().size());
        assertEquals(1, response.restaurants().size());
        assertEquals(1, response.customers().size());

        ArgumentCaptor<AppUser> userCaptor = ArgumentCaptor.forClass(AppUser.class);
        verify(appUserRepository, times(4)).saveAndFlush(userCaptor.capture());
        List<AppUser> savedUsers = userCaptor.getAllValues();

        Set<String> emails = new HashSet<>();
        for (AppUser user : savedUsers) {
            assertTrue(emails.add(user.getEmail()), "Each eval actor must have a unique email");
            assertNotNull(user.getPassword());
            assertTrue(user.getPassword().startsWith("$2"), "Password must be BCrypt-hashed");
        }
        assertEquals(UserRole.RIDER, savedUsers.get(0).getRole());
        assertEquals(UserRole.RIDER, savedUsers.get(1).getRole());
        assertEquals(UserRole.RESTAURANT, savedUsers.get(2).getRole());
        assertEquals(UserRole.CUSTOMER, savedUsers.get(3).getRole());

        // Verify JWTs encode matching userId and role claims.
        for (int i = 0; i < 2; i++) {
            assertEquals(2, response.riders().get(i).capacity());
            String token = response.riders().get(i).token();
            assertEquals(response.riders().get(i).id().toString(), jwtService.extractUserId(token));
            assertEquals("RIDER", jwtService.extractRole(token));
            assertTrue(jwtService.isTokenValid(token, savedUsers.get(i)));
        }
        String restaurantToken = response.restaurants().get(0).token();
        assertEquals(response.restaurants().get(0).id().toString(), jwtService.extractUserId(restaurantToken));
        assertEquals("RESTAURANT", jwtService.extractRole(restaurantToken));
        assertTrue(jwtService.isTokenValid(restaurantToken, savedUsers.get(2)));

        String customerToken = response.customers().get(0).token();
        assertEquals(response.customers().get(0).id().toString(), jwtService.extractUserId(customerToken));
        assertEquals("CUSTOMER", jwtService.extractRole(customerToken));
        assertTrue(jwtService.isTokenValid(customerToken, savedUsers.get(3)));

        // Verify RiderDispatchProfile records.
        ArgumentCaptor<RiderDispatchProfile> profileCaptor = ArgumentCaptor.forClass(RiderDispatchProfile.class);
        verify(riderDispatchProfileRepository, times(2)).saveAndFlush(profileCaptor.capture());
        for (RiderDispatchProfile profile : profileCaptor.getAllValues()) {
            assertEquals(2, profile.getMaxCapacity());
            assertEquals(0, profile.getActiveOrderCount());
        }

        // Verify Redis rider locations initialized near base coordinates with matching RIDER principal.
        ArgumentCaptor<CustomUserDetails> riderPrincipalCaptor = ArgumentCaptor.forClass(CustomUserDetails.class);
        ArgumentCaptor<UUID> riderIdCaptor = ArgumentCaptor.forClass(UUID.class);
        ArgumentCaptor<UpdateRiderLocationRequest> riderLocCaptor = ArgumentCaptor.forClass(UpdateRiderLocationRequest.class);
        verify(riderLocationService, times(2)).updateLocation(
                riderPrincipalCaptor.capture(), riderIdCaptor.capture(), riderLocCaptor.capture());
        for (int i = 0; i < 2; i++) {
            assertEquals(riderIdCaptor.getAllValues().get(i), riderPrincipalCaptor.getAllValues().get(i).getUserId());
            assertTrue(riderPrincipalCaptor.getAllValues().get(i).getAuthorities().stream()
                    .anyMatch(a -> a.getAuthority().equals("ROLE_RIDER")));
            assertTrue(Math.abs(riderLocCaptor.getAllValues().get(i).getLatitude() - 28.6315) < 0.01);
            assertTrue(Math.abs(riderLocCaptor.getAllValues().get(i).getLongitude() - 77.2167) < 0.01);
        }

        // Verify restaurant pickup location initialized near base coordinates with matching RESTAURANT principal.
        ArgumentCaptor<CustomUserDetails> restPrincipalCaptor = ArgumentCaptor.forClass(CustomUserDetails.class);
        ArgumentCaptor<UUID> restIdCaptor = ArgumentCaptor.forClass(UUID.class);
        ArgumentCaptor<UpdateRestaurantLocationRequest> restLocCaptor = ArgumentCaptor.forClass(UpdateRestaurantLocationRequest.class);
        verify(restaurantLocationService).upsertLocation(
                restPrincipalCaptor.capture(), restIdCaptor.capture(), restLocCaptor.capture());
        assertEquals(restIdCaptor.getValue(), restPrincipalCaptor.getValue().getUserId());
        assertTrue(restPrincipalCaptor.getValue().getAuthorities().stream()
                .anyMatch(a -> a.getAuthority().equals("ROLE_RESTAURANT")));
        assertTrue(Math.abs(restLocCaptor.getValue().getLatitude() - 28.6315) < 0.01);
        assertTrue(Math.abs(restLocCaptor.getValue().getLongitude() - 77.2167) < 0.01);
    }

    @Test
    void defaultsRiderCapacityToOneWhenOmitted() {
        EvalActorsRequest request = new EvalActorsRequest(1, 0, 0, new NearLocation(28.6315, 77.2167), null);

        EvalActorsResponse response = service.provisionActors(request);

        assertEquals(1, response.riders().size());
        assertEquals(1, response.riders().get(0).capacity());

        ArgumentCaptor<RiderDispatchProfile> profileCaptor = ArgumentCaptor.forClass(RiderDispatchProfile.class);
        verify(riderDispatchProfileRepository).saveAndFlush(profileCaptor.capture());
        assertEquals(1, profileCaptor.getValue().getMaxCapacity());
    }

    @Test
    void partialFailureCleansUpPreviouslySeededRedisRiderKeysAndRethrows() {
        AtomicInteger callCount = new AtomicInteger(0);
        UUID[] riderIds = new UUID[2];
        when(riderLocationService.updateLocation(any(), any(), any())).thenAnswer(invocation -> {
            int idx = callCount.getAndIncrement();
            riderIds[idx] = invocation.getArgument(1);
            if (idx == 0) {
                return null;
            }
            throw new IllegalStateException("Simulated Redis failure on second rider");
        });

        EvalActorsRequest request = new EvalActorsRequest(2, 1, 1, new NearLocation(28.6315, 77.2167), 2);

        IllegalStateException ex = assertThrows(IllegalStateException.class, () -> service.provisionActors(request));
        assertEquals("Simulated Redis failure on second rider", ex.getMessage());

        assertNotNull(riderIds[0]);
        assertNotNull(riderIds[1]);
        verify(geoOperations).remove(RiderLocationServiceImpl.RIDERS_GEO_KEY, riderIds[0].toString());
        verify(stringRedisTemplate).delete(RiderLocationServiceImpl.lastSeenKey(riderIds[0]));
        verify(geoOperations).remove(RiderLocationServiceImpl.RIDERS_GEO_KEY, riderIds[1].toString());
        verify(stringRedisTemplate).delete(RiderLocationServiceImpl.lastSeenKey(riderIds[1]));
        verifyNoInteractions(restaurantLocationService);
    }

    @Test
    void partialRedisInitializationFailureInsideUpdateLocationCleansUpFailingRider() {
        UUID[] failingRiderId = new UUID[1];
        when(riderLocationService.updateLocation(any(), any(), any())).thenAnswer(invocation -> {
            failingRiderId[0] = invocation.getArgument(1);
            // Simulates GEOADD succeeding followed by a failure while setting the last-seen key.
            throw new IllegalStateException("Simulated Redis SET last-seen failure");
        });

        EvalActorsRequest request = new EvalActorsRequest(1, 1, 1, new NearLocation(28.6315, 77.2167), 2);

        IllegalStateException ex = assertThrows(IllegalStateException.class, () -> service.provisionActors(request));
        assertEquals("Simulated Redis SET last-seen failure", ex.getMessage());

        assertNotNull(failingRiderId[0]);
        verify(geoOperations).remove(RiderLocationServiceImpl.RIDERS_GEO_KEY, failingRiderId[0].toString());
        verify(stringRedisTemplate).delete(RiderLocationServiceImpl.lastSeenKey(failingRiderId[0]));
        verifyNoInteractions(restaurantLocationService);
    }

    @Test
    void redisCleanupFailureDoesNotMaskOriginalProvisioningException() {
        when(riderLocationService.updateLocation(any(), any(), any()))
                .thenReturn(null)
                .thenThrow(new IllegalStateException("Primary failure"));
        doThrow(new RuntimeException("Cleanup failure"))
                .when(geoOperations).remove(eq(RiderLocationServiceImpl.RIDERS_GEO_KEY), anyString());

        EvalActorsRequest request = new EvalActorsRequest(2, 0, 0, new NearLocation(28.6315, 77.2167), 1);

        IllegalStateException ex = assertThrows(IllegalStateException.class, () -> service.provisionActors(request));
        assertEquals("Primary failure", ex.getMessage());
    }

    @Test
    void validatesRequestBoundsAtServiceLayer() {
        assertThrows(IllegalArgumentException.class, () -> service.provisionActors(null));
        assertThrows(IllegalArgumentException.class,
                () -> service.provisionActors(new EvalActorsRequest(1, 0, 0, null, 1)));
        assertThrows(IllegalArgumentException.class,
                () -> service.provisionActors(new EvalActorsRequest(1, 0, 0, new NearLocation(Double.NaN, 77.2), 1)));
        assertThrows(IllegalArgumentException.class,
                () -> service.provisionActors(new EvalActorsRequest(1, 0, 0, new NearLocation(28.6, 181.0), 1)));
        assertThrows(IllegalArgumentException.class,
                () -> service.provisionActors(new EvalActorsRequest(-1, 0, 0, new NearLocation(28.6, 77.2), 1)));
        assertThrows(IllegalArgumentException.class,
                () -> service.provisionActors(new EvalActorsRequest(51, 0, 0, new NearLocation(28.6, 77.2), 1)));
        assertThrows(IllegalArgumentException.class,
                () -> service.provisionActors(new EvalActorsRequest(1, 0, 0, new NearLocation(28.6, 77.2), 0)));
        assertThrows(IllegalArgumentException.class,
                () -> service.provisionActors(new EvalActorsRequest(1, 0, 0, new NearLocation(28.6, 77.2), 21)));

        verifyNoInteractions(appUserRepository, riderDispatchProfileRepository, riderLocationService, restaurantLocationService);
    }
}
