package com.tomatolive.modules.order.repository;

import com.tomatolive.modules.order.entity.OrderIdempotencyKey;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;

/**
 * Spring Data JPA repository for persistent order creation idempotency keys.
 */
public interface OrderIdempotencyKeyRepository extends JpaRepository<OrderIdempotencyKey, UUID> {

    Optional<OrderIdempotencyKey> findByCustomerIdAndIdempotencyKey(UUID customerId, String idempotencyKey);
}
