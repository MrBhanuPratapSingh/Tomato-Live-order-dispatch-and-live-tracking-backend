package com.tomatolive.modules.order.repository;

import com.tomatolive.modules.dispatch.enums.OfferStatus;
import com.tomatolive.modules.order.entity.Order;
import com.tomatolive.modules.order.enums.OrderStatus;
import jakarta.persistence.LockModeType;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

/**
 * Spring Data JPA repository for {@link Order} persistence operations.
 */
public interface OrderRepository extends JpaRepository<Order, UUID> {

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT o FROM Order o WHERE o.id = :id")
    Optional<Order> findByIdForUpdate(@Param("id") UUID id);

    List<Order> findByCustomerIdOrderByCreatedAtDesc(UUID customerId);

    List<Order> findByRestaurantIdOrderByCreatedAtDesc(UUID restaurantId);

    List<Order> findByStatusOrderByCreatedAtDesc(OrderStatus status);

    List<Order> findByCustomerIdAndStatusOrderByCreatedAtDesc(UUID customerId, OrderStatus status);

    List<Order> findByRestaurantIdAndStatusOrderByCreatedAtDesc(UUID restaurantId, OrderStatus status);

    Optional<Order> findByIdAndCustomerId(UUID id, UUID customerId);

    Optional<Order> findByIdAndRestaurantId(UUID id, UUID restaurantId);

    /**
     * Returns oldest unassigned READY orders that have a configured restaurant pickup location
     * and no active non-expired PENDING rider offer. Bounded via {@code pageable}.
     */
    @Query("SELECT o FROM Order o "
            + "WHERE o.status = :readyStatus "
            + "AND o.assignedRiderId IS NULL "
            + "AND EXISTS (SELECT 1 FROM RestaurantLocation rl WHERE rl.restaurantId = o.restaurantId) "
            + "AND NOT EXISTS (SELECT 1 FROM RiderOffer ro "
            + "    WHERE ro.orderId = o.id AND ro.status = :pendingStatus AND ro.expiresAt > :nowUtc) "
            + "ORDER BY o.createdAt ASC")
    List<Order> findUnassignedReadyOrdersEligibleForDispatch(
            @Param("readyStatus") OrderStatus readyStatus,
            @Param("pendingStatus") OfferStatus pendingStatus,
            @Param("nowUtc") LocalDateTime nowUtc,
            Pageable pageable
    );
}
