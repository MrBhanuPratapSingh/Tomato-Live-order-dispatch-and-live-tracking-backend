package com.tomatolive.modules.payment.repository;

import com.tomatolive.modules.payment.entity.PaymentWebhookEvent;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;

/**
 * Persistence operations for {@link PaymentWebhookEvent}.
 */
public interface PaymentWebhookEventRepository extends JpaRepository<PaymentWebhookEvent, UUID> {

    Optional<PaymentWebhookEvent> findByEventId(String eventId);

    List<PaymentWebhookEvent> findByOrderIdOrderByReceivedAtDesc(UUID orderId);
}
