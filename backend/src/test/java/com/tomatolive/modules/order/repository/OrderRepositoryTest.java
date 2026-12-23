package com.tomatolive.modules.order.repository;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tomatolive.modules.order.entity.Order;
import com.tomatolive.modules.order.enums.OrderStatus;
import java.lang.reflect.Method;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.repository.query.parser.PartTree;

class OrderRepositoryTest {

    @Test
    void extendsJpaRepositoryForOrderAndUuid() {
        assertTrue(JpaRepository.class.isAssignableFrom(OrderRepository.class));
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "findByCustomerIdOrderByCreatedAtDesc",
            "findByRestaurantIdOrderByCreatedAtDesc",
            "findByStatusOrderByCreatedAtDesc",
            "findByCustomerIdAndStatusOrderByCreatedAtDesc",
            "findByRestaurantIdAndStatusOrderByCreatedAtDesc",
            "findByIdAndCustomerId",
            "findByIdAndRestaurantId"
    })
    void derivedQueryMethodNamesMatchOrderEntityProperties(String methodName) {
        assertDoesNotThrow(() -> new PartTree(methodName, Order.class));
    }

    @Test
    void exposesExpectedRepositoryQuerySignatures() throws Exception {
        Method byCustomer = OrderRepository.class.getMethod("findByCustomerIdOrderByCreatedAtDesc", UUID.class);
        Method byRestaurant = OrderRepository.class.getMethod("findByRestaurantIdOrderByCreatedAtDesc", UUID.class);
        Method byStatus = OrderRepository.class.getMethod("findByStatusOrderByCreatedAtDesc", OrderStatus.class);
        Method byCustomerAndStatus = OrderRepository.class
                .getMethod("findByCustomerIdAndStatusOrderByCreatedAtDesc", UUID.class, OrderStatus.class);
        Method byRestaurantAndStatus = OrderRepository.class
                .getMethod("findByRestaurantIdAndStatusOrderByCreatedAtDesc", UUID.class, OrderStatus.class);

        assertEquals(List.class, byCustomer.getReturnType());
        assertEquals(List.class, byRestaurant.getReturnType());
        assertEquals(List.class, byStatus.getReturnType());
        assertEquals(List.class, byCustomerAndStatus.getReturnType());
        assertEquals(List.class, byRestaurantAndStatus.getReturnType());
    }
}
