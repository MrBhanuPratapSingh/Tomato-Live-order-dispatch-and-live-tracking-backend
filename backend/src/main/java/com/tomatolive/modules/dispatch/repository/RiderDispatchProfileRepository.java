package com.tomatolive.modules.dispatch.repository;

import com.tomatolive.modules.dispatch.entity.RiderDispatchProfile;
import jakarta.persistence.LockModeType;
import java.time.LocalDateTime;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

/**
 * Persistence and atomic capacity operations for {@link RiderDispatchProfile}.
 */
public interface RiderDispatchProfileRepository extends JpaRepository<RiderDispatchProfile, UUID> {

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT p FROM RiderDispatchProfile p WHERE p.riderId = :riderId")
    Optional<RiderDispatchProfile> findByRiderIdForUpdate(@Param("riderId") UUID riderId);

    /**
     * Atomically reserves one delivery slot for the rider if capacity allows.
     *
     * @return number of rows updated (1 if reserved, 0 if rider is at full capacity)
     */
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("UPDATE RiderDispatchProfile p "
            + "SET p.activeOrderCount = p.activeOrderCount + 1, p.updatedAt = :now "
            + "WHERE p.riderId = :riderId AND p.activeOrderCount < p.maxCapacity")
    int tryIncrementActiveOrders(@Param("riderId") UUID riderId, @Param("now") LocalDateTime now);

    /**
     * Atomically releases one delivery slot when an assigned order is delivered.
     */
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("UPDATE RiderDispatchProfile p "
            + "SET p.activeOrderCount = p.activeOrderCount - 1, p.updatedAt = :now "
            + "WHERE p.riderId = :riderId AND p.activeOrderCount > 0")
    int tryDecrementActiveOrders(@Param("riderId") UUID riderId, @Param("now") LocalDateTime now);
}
