package com.tomatolive.modules.restaurant.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.tomatolive.modules.auth.entity.AppUser;
import com.tomatolive.modules.auth.entity.UserRole;
import com.tomatolive.modules.auth.repository.AppUserRepository;
import com.tomatolive.modules.restaurant.dto.RestaurantLocationResponse;
import com.tomatolive.modules.restaurant.dto.RestaurantSummaryResponse;
import com.tomatolive.modules.restaurant.dto.UpdateRestaurantLocationRequest;
import com.tomatolive.modules.restaurant.entity.RestaurantLocation;
import com.tomatolive.modules.restaurant.repository.RestaurantLocationRepository;
import com.tomatolive.security.CustomUserDetails;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.authority.SimpleGrantedAuthority;

@ExtendWith(MockitoExtension.class)
class RestaurantLocationServiceImplTest {

    @Mock
    private RestaurantLocationRepository repository;

    @Mock
    private AppUserRepository appUserRepository;

    private RestaurantLocationServiceImpl service;
    private UUID restaurantId;
    private CustomUserDetails restaurantPrincipal;

    @BeforeEach
    void setUp() {
        service = new RestaurantLocationServiceImpl(repository, appUserRepository);
        restaurantId = UUID.randomUUID();
        restaurantPrincipal = new CustomUserDetails(
                restaurantId,
                "kitchen@example.com",
                "bcrypt-hash",
                List.of(new SimpleGrantedAuthority("ROLE_RESTAURANT"))
        );
    }

    @Test
    void createsNewLocationForOwningRestaurant() {
        when(repository.findById(restaurantId)).thenReturn(Optional.empty());
        when(repository.saveAndFlush(any(RestaurantLocation.class))).thenAnswer(inv -> inv.getArgument(0));

        RestaurantLocationResponse response = service.upsertLocation(
                restaurantPrincipal,
                restaurantId,
                new UpdateRestaurantLocationRequest(28.5355, 77.3910)
        );

        assertEquals(restaurantId, response.restaurantId());
        assertEquals(28.5355, response.latitude());
        assertEquals(77.3910, response.longitude());
        assertNotNull(response.updatedAt());
    }

    @Test
    void updatesExistingLocationForOwningRestaurant() {
        RestaurantLocation existing = new RestaurantLocation(restaurantId, 28.5000, 77.3000);
        when(repository.findById(restaurantId)).thenReturn(Optional.of(existing));
        when(repository.saveAndFlush(existing)).thenReturn(existing);

        RestaurantLocationResponse response = service.upsertLocation(
                restaurantPrincipal,
                restaurantId,
                new UpdateRestaurantLocationRequest(28.5355, 77.3910)
        );

        assertEquals(28.5355, response.latitude());
        assertEquals(77.3910, response.longitude());
        assertNotNull(response.updatedAt());
    }

    @Test
    void rejectsRestaurantUpdatingAnotherRestaurantsLocation() {
        UUID otherRestaurantId = UUID.randomUUID();

        assertThrows(
                AccessDeniedException.class,
                () -> service.upsertLocation(
                        restaurantPrincipal,
                        otherRestaurantId,
                        new UpdateRestaurantLocationRequest(28.5355, 77.3910)
                )
        );
        verify(repository, never()).saveAndFlush(any(RestaurantLocation.class));
    }

    @Test
    void rejectsNonRestaurantPrincipal() {
        CustomUserDetails customerPrincipal = new CustomUserDetails(
                restaurantId,
                "customer@example.com",
                "bcrypt-hash",
                List.of(new SimpleGrantedAuthority("ROLE_CUSTOMER"))
        );

        assertThrows(
                AccessDeniedException.class,
                () -> service.upsertLocation(
                        customerPrincipal,
                        restaurantId,
                        new UpdateRestaurantLocationRequest(28.5355, 77.3910)
                )
        );
        verify(repository, never()).saveAndFlush(any(RestaurantLocation.class));
    }

    @Test
    void listsRestaurantsWithOptionalPickupCoordinatesAndNoSensitiveFields() {
        AppUser withLoc = new AppUser("Spice Hub", "spice@example.com", "secret-hash", UserRole.RESTAURANT);
        withLoc.setId(restaurantId);
        UUID secondId = UUID.randomUUID();
        AppUser withoutLoc = new AppUser("Ramu", "ramu@example.com", "secret-hash", UserRole.RESTAURANT);
        withoutLoc.setId(secondId);

        when(appUserRepository.findByRoleOrderByNameAscCreatedAtAsc(UserRole.RESTAURANT))
                .thenReturn(List.of(withoutLoc, withLoc));
        when(repository.findAll())
                .thenReturn(List.of(new RestaurantLocation(restaurantId, 28.6315, 77.2167)));

        List<RestaurantSummaryResponse> result = service.listRestaurants();

        assertEquals(2, result.size());
        assertEquals(secondId, result.get(0).id());
        assertEquals("Ramu", result.get(0).name());
        assertEquals(false, result.get(0).locationConfigured());
        assertEquals(restaurantId, result.get(1).id());
        assertEquals("Spice Hub", result.get(1).name());
        assertEquals(true, result.get(1).locationConfigured());
        assertEquals(28.6315, result.get(1).latitude());
        assertEquals(77.2167, result.get(1).longitude());
    }

    @Test
    void listRestaurantsReturnsEmptyListWhenNoneExist() {
        when(appUserRepository.findByRoleOrderByNameAscCreatedAtAsc(UserRole.RESTAURANT))
                .thenReturn(List.of());

        assertEquals(List.of(), service.listRestaurants());
        verify(repository, never()).findAll();
    }

    @Test
    void rejectsNullAndOutOfRangeCoordinates() {
        assertThrows(IllegalArgumentException.class,
                () -> service.upsertLocation(restaurantPrincipal, restaurantId, new UpdateRestaurantLocationRequest(null, 77.3910)));
        assertThrows(IllegalArgumentException.class,
                () -> service.upsertLocation(restaurantPrincipal, restaurantId, new UpdateRestaurantLocationRequest(28.5355, null)));
        assertThrows(IllegalArgumentException.class,
                () -> service.upsertLocation(restaurantPrincipal, restaurantId, new UpdateRestaurantLocationRequest(95.0, 77.3910)));
        assertThrows(IllegalArgumentException.class,
                () -> service.upsertLocation(restaurantPrincipal, restaurantId, new UpdateRestaurantLocationRequest(28.5355, -185.0)));
    }
}
