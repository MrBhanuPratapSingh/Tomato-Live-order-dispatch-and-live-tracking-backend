package com.tomatolive.modules.order.enums;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

class OrderStatusTest {

    @Test
    void containsExpectedLifecycleValues() {
        OrderStatus[] expected = {
                OrderStatus.PLACED,
                OrderStatus.ACCEPTED,
                OrderStatus.READY,
                OrderStatus.PICKED_UP,
                OrderStatus.DELIVERED,
                OrderStatus.CANCELLED
        };

        assertEquals(6, OrderStatus.values().length);
        assertArrayEquals(expected, OrderStatus.values());
    }
}
