package com.tomatolive.modules.dispatch.repository;

import com.tomatolive.modules.dispatch.entity.RiderOffer;
import com.tomatolive.modules.dispatch.enums.OfferStatus;
import jakarta.persistence.LockModeType;
import java.time.LocalDateTime;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

/**
 * Persistence operations for {@link RiderOffer}.
 */
public interface RiderOfferRepository extends JpaRepository<RiderOffer, UUID> {

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT o FROM RiderOffer o WHERE o.id = :id")
    Optional<RiderOffer> findByIdForUpdate(@Param("id") UUID id);

    List<RiderOffer> findByOrderId(UUID orderId);

    List<RiderOffer> findByOrderIdAndStatus(UUID orderId, OfferStatus status);

    /**
     * Locks offers for an order in deterministic ID order to avoid deadlocks with
     * {@code DispatchServiceImpl.acceptOffer} (which locks {@code rider_offers} before {@code orders}).
     */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT o FROM RiderOffer o WHERE o.orderId = :orderId AND o.status = :status ORDER BY o.id ASC")
    List<RiderOffer> findByOrderIdAndStatusForUpdate(
            @Param("orderId") UUID orderId,
            @Param("status") OfferStatus status
    );

    List<RiderOffer> findByRiderIdAndStatusOrderByCreatedAtAsc(UUID riderId, OfferStatus status);

    List<RiderOffer> findByStatusAndExpiresAtLessThanEqual(OfferStatus status, LocalDateTime now);

    boolean existsByOrderIdAndStatus(UUID orderId, OfferStatus status);

    long countByRiderIdAndStatusAndExpiresAtAfter(UUID riderId, OfferStatus status, LocalDateTime now);

    interface RiderPendingOfferCount {
        UUID getRiderId();

        long getPendingCount();
    }

    /**
     * Returns active unexpired pending offer counts grouped by rider ID in a single query.
     * Riders with zero matching pending offers are omitted from the returned list.
     */
    @Query("SELECT ro.riderId AS riderId, COUNT(ro) AS pendingCount "
            + "FROM RiderOffer ro "
            + "WHERE ro.riderId IN :riderIds "
            + "AND ro.status = :status "
            + "AND ro.expiresAt > :now "
            + "GROUP BY ro.riderId")
    List<RiderPendingOfferCount> countPendingOffersByRiderIds(
            @Param("riderIds") Collection<UUID> riderIds,
            @Param("status") OfferStatus status,
            @Param("now") LocalDateTime now
    );
}
