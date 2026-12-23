package com.tomatolive.modules.restaurant.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.tomatolive.modules.restaurant.dto.RestaurantLocationResponse;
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

    private RestaurantLocationServiceImpl service;
    private UUID restaurantId;
    private CustomUserDetails restaurantPrincipal;

    @BeforeEach
    void setUp() {
        service = new RestaurantLocationServiceImpl(repository);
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
