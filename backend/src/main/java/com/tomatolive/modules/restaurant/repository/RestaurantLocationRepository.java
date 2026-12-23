package com.tomatolive.modules.restaurant.repository;

import com.tomatolive.modules.restaurant.entity.RestaurantLocation;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;

/**
 * Spring Data JPA repository for {@link RestaurantLocation}.
 */
public interface RestaurantLocationRepository extends JpaRepository<RestaurantLocation, UUID> {
}
