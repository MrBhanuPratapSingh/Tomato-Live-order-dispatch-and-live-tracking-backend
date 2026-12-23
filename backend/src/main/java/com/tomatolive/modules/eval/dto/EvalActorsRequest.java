package com.tomatolive.modules.eval.dto;

import com.fasterxml.jackson.annotation.JsonProperty;
import jakarta.validation.Valid;
import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;

/**
 * Request payload for {@code POST /api/eval/actors}.
 */
public class EvalActorsRequest {

    public static final int MAX_ACTORS_PER_ROLE = 50;
    public static final int MAX_RIDER_CAPACITY = 20;

    @Min(value = 0, message = "Riders count must be non-negative")
    @Max(value = MAX_ACTORS_PER_ROLE, message = "Riders count must not exceed " + MAX_ACTORS_PER_ROLE)
    private int riders;

    @Min(value = 0, message = "Restaurants count must be non-negative")
    @Max(value = MAX_ACTORS_PER_ROLE, message = "Restaurants count must not exceed " + MAX_ACTORS_PER_ROLE)
    private int restaurants;

    @Min(value = 0, message = "Customers count must be non-negative")
    @Max(value = MAX_ACTORS_PER_ROLE, message = "Customers count must not exceed " + MAX_ACTORS_PER_ROLE)
    private int customers;

    @Valid
    @NotNull(message = "Location 'near' is required")
    private NearLocation near;

    @JsonProperty("rider_capacity")
    @Min(value = 1, message = "Rider capacity must be at least 1")
    @Max(value = MAX_RIDER_CAPACITY, message = "Rider capacity must not exceed " + MAX_RIDER_CAPACITY)
    private Integer riderCapacity;

    public EvalActorsRequest() {
    }

    public EvalActorsRequest(int riders, int restaurants, int customers, NearLocation near, Integer riderCapacity) {
        this.riders = riders;
        this.restaurants = restaurants;
        this.customers = customers;
        this.near = near;
        this.riderCapacity = riderCapacity;
    }

    public int getRiders() {
        return riders;
    }

    public void setRiders(int riders) {
        this.riders = riders;
    }

    public int getRestaurants() {
        return restaurants;
    }

    public void setRestaurants(int restaurants) {
        this.restaurants = restaurants;
    }

    public int getCustomers() {
        return customers;
    }

    public void setCustomers(int customers) {
        this.customers = customers;
    }

    public NearLocation getNear() {
        return near;
    }

    public void setNear(NearLocation near) {
        this.near = near;
    }

    public Integer getRiderCapacity() {
        return riderCapacity;
    }

    public void setRiderCapacity(Integer riderCapacity) {
        this.riderCapacity = riderCapacity;
    }

    public int resolvedRiderCapacity() {
        return riderCapacity != null ? riderCapacity : 1;
    }

    public static class NearLocation {

        @NotNull(message = "Latitude is required")
        @DecimalMin(value = "-90.0", message = "Latitude must be at least -90")
        @DecimalMax(value = "90.0", message = "Latitude must be at most 90")
        private Double lat;

        @NotNull(message = "Longitude is required")
        @DecimalMin(value = "-180.0", message = "Longitude must be at least -180")
        @DecimalMax(value = "180.0", message = "Longitude must be at most 180")
        private Double lng;

        public NearLocation() {
        }

        public NearLocation(Double lat, Double lng) {
            this.lat = lat;
            this.lng = lng;
        }

        public Double getLat() {
            return lat;
        }

        public void setLat(Double lat) {
            this.lat = lat;
        }

        public Double getLng() {
            return lng;
        }

        public void setLng(Double lng) {
            this.lng = lng;
        }
    }
}
