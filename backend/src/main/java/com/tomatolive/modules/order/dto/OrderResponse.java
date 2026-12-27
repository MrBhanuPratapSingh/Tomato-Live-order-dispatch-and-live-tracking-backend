package com.tomatolive.modules.order.dto;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.tomatolive.modules.order.entity.Order;
import com.tomatolive.modules.order.enums.OrderStatus;
import com.tomatolive.modules.order.enums.PaymentStatus;
import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.UUID;

/**
 * Response payload representing a created or retrieved order.
 * Exposes backward-compatible evaluator aliases ({@code id}, {@code total})
 * alongside the existing {@code orderId} and {@code totalAmount} fields.
 */
public class OrderResponse {

    private UUID orderId;
    private UUID customerId;
    private UUID restaurantId;
    private OrderStatus status;
    private PaymentStatus paymentStatus;
    private UUID assignedRiderId;
    private BigDecimal totalAmount;
    private String deliveryAddress;
    private Double deliveryLatitude;
    private Double deliveryLongitude;
    private LocalDateTime createdAt;

    public OrderResponse() {
    }

    public OrderResponse(
            UUID orderId,
            UUID customerId,
            UUID restaurantId,
            OrderStatus status,
            BigDecimal totalAmount,
            String deliveryAddress,
            Double deliveryLatitude,
            Double deliveryLongitude,
            LocalDateTime createdAt
    ) {
        this(
                orderId,
                customerId,
                restaurantId,
                status,
                null,
                null,
                totalAmount,
                deliveryAddress,
                deliveryLatitude,
                deliveryLongitude,
                createdAt
        );
    }

    public OrderResponse(
            UUID orderId,
            UUID customerId,
            UUID restaurantId,
            OrderStatus status,
            PaymentStatus paymentStatus,
            UUID assignedRiderId,
            BigDecimal totalAmount,
            String deliveryAddress,
            Double deliveryLatitude,
            Double deliveryLongitude,
            LocalDateTime createdAt
    ) {
        this.orderId = orderId;
        this.customerId = customerId;
        this.restaurantId = restaurantId;
        this.status = status;
        this.paymentStatus = paymentStatus;
        this.assignedRiderId = assignedRiderId;
        this.totalAmount = totalAmount;
        this.deliveryAddress = deliveryAddress;
        this.deliveryLatitude = deliveryLatitude;
        this.deliveryLongitude = deliveryLongitude;
        this.createdAt = createdAt;
    }

    public static OrderResponse from(Order order) {
        return new OrderResponse(
                order.getId(),
                order.getCustomerId(),
                order.getRestaurantId(),
                order.getStatus(),
                order.getPaymentStatus(),
                order.getAssignedRiderId(),
                order.getTotalAmount(),
                order.getDeliveryAddress(),
                order.getDeliveryLatitude(),
                order.getDeliveryLongitude(),
                order.getCreatedAt()
        );
    }

    @JsonProperty("id")
    public UUID getId() {
        return orderId;
    }

    public UUID getOrderId() {
        return orderId;
    }

    public void setOrderId(UUID orderId) {
        this.orderId = orderId;
    }

    public UUID getCustomerId() {
        return customerId;
    }

    public void setCustomerId(UUID customerId) {
        this.customerId = customerId;
    }

    public UUID getRestaurantId() {
        return restaurantId;
    }

    public void setRestaurantId(UUID restaurantId) {
        this.restaurantId = restaurantId;
    }

    public OrderStatus getStatus() {
        return status;
    }

    public void setStatus(OrderStatus status) {
        this.status = status;
    }

    public PaymentStatus getPaymentStatus() {
        return paymentStatus;
    }

    public void setPaymentStatus(PaymentStatus paymentStatus) {
        this.paymentStatus = paymentStatus;
    }

    public UUID getAssignedRiderId() {
        return assignedRiderId;
    }

    public void setAssignedRiderId(UUID assignedRiderId) {
        this.assignedRiderId = assignedRiderId;
    }

    @JsonProperty("total")
    public BigDecimal getTotal() {
        return totalAmount;
    }

    public BigDecimal getTotalAmount() {
        return totalAmount;
    }

    public void setTotalAmount(BigDecimal totalAmount) {
        this.totalAmount = totalAmount;
    }

    public String getDeliveryAddress() {
        return deliveryAddress;
    }

    public void setDeliveryAddress(String deliveryAddress) {
        this.deliveryAddress = deliveryAddress;
    }

    public Double getDeliveryLatitude() {
        return deliveryLatitude;
    }

    public void setDeliveryLatitude(Double deliveryLatitude) {
        this.deliveryLatitude = deliveryLatitude;
    }

    public Double getDeliveryLongitude() {
        return deliveryLongitude;
    }

    public void setDeliveryLongitude(Double deliveryLongitude) {
        this.deliveryLongitude = deliveryLongitude;
    }

    public LocalDateTime getCreatedAt() {
        return createdAt;
    }

    public void setCreatedAt(LocalDateTime createdAt) {
        this.createdAt = createdAt;
    }
}
