package com.tomatolive.modules.order.repository;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tomatolive.modules.order.entity.OrderIdempotencyKey;
import java.lang.reflect.Method;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.repository.query.parser.PartTree;

class OrderIdempotencyKeyRepositoryTest {

    @Test
    void extendsJpaRepositoryForIdempotencyKeyAndUuid() {
        assertTrue(JpaRepository.class.isAssignableFrom(OrderIdempotencyKeyRepository.class));
    }

    @Test
    void derivedQueryMatchesEntityProperties() throws Exception {
        assertDoesNotThrow(() -> new PartTree("findByCustomerIdAndIdempotencyKey", OrderIdempotencyKey.class));
        Method method = OrderIdempotencyKeyRepository.class
                .getMethod("findByCustomerIdAndIdempotencyKey", UUID.class, String.class);
        assertEquals(Optional.class, method.getReturnType());
    }
}
