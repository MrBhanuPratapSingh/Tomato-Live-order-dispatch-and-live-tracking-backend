package com.tomatolive.modules.order.entity;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tomatolive.modules.order.enums.OrderStatus;
import com.tomatolive.modules.order.enums.PaymentStatus;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import java.lang.reflect.Field;
import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class OrderTest {

    @Test
    void constructorAndAccessorsStoreOrderFields() {
        UUID orderId = UUID.randomUUID();
        UUID customerId = UUID.randomUUID();
        UUID restaurantId = UUID.randomUUID();
        BigDecimal totalAmount = new BigDecimal("499.50");
        String address = "221B Baker Street";
        Double latitude = 12.9716;
        Double longitude = 77.5946;
        LocalDateTime createdAt = LocalDateTime.of(2026, 12, 23, 2, 0);
        LocalDateTime updatedAt = LocalDateTime.of(2026, 12, 23, 2, 5);

        Order order = new Order(
                customerId,
                restaurantId,
                OrderStatus.PLACED,
                totalAmount,
                address,
                latitude,
                longitude
        );
        order.setId(orderId);
        order.setCreatedAt(createdAt);
        order.setUpdatedAt(updatedAt);
        order.setVersion(1L);

        assertEquals(orderId, order.getId());
        assertEquals(customerId, order.getCustomerId());
        assertEquals(restaurantId, order.getRestaurantId());
        assertEquals(OrderStatus.PLACED, order.getStatus());
        assertEquals(PaymentStatus.PENDING, order.getPaymentStatus());
        assertEquals(totalAmount, order.getTotalAmount());
        assertEquals(address, order.getDeliveryAddress());
        assertEquals(latitude, order.getDeliveryLatitude());
        assertEquals(longitude, order.getDeliveryLongitude());
        assertEquals(createdAt, order.getCreatedAt());
        assertEquals(updatedAt, order.getUpdatedAt());
        assertEquals(1L, order.getVersion());
    }

    @Test
    void lifecycleCallbacksInitializeAndUpdateTimestampsAndDefaultStatus() {
        Order order = new Order();
        order.onCreate();

        assertEquals(OrderStatus.PLACED, order.getStatus());
        assertEquals(PaymentStatus.PENDING, order.getPaymentStatus());
        assertNotNull(order.getCreatedAt());
        assertNotNull(order.getUpdatedAt());

        LocalDateTime previousUpdatedAt = order.getUpdatedAt().minusMinutes(5);
        order.setUpdatedAt(previousUpdatedAt);

        order.onUpdate();

        assertTrue(order.getUpdatedAt().isAfter(previousUpdatedAt));
    }

    @Test
    void mapsToOrdersTableAndUsesOptimisticLockingVersion() throws Exception {
        Table table = Order.class.getAnnotation(Table.class);
        assertNotNull(table);
        assertEquals("orders", table.name());

        Field versionField = Order.class.getDeclaredField("version");
        assertNotNull(versionField.getAnnotation(Version.class));
        assertEquals(Long.class, versionField.getType());
    }
}
