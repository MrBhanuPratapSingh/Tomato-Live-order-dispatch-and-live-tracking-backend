package com.tomatolive.modules.eval.controller;

import static org.hamcrest.Matchers.hasSize;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.tomatolive.common.exception.GlobalExceptionHandler;
import com.tomatolive.config.CorsConfig;
import com.tomatolive.config.SecurityConfig;
import com.tomatolive.modules.eval.dto.EvalActorsRequest;
import com.tomatolive.modules.eval.dto.EvalActorsResponse;
import com.tomatolive.modules.eval.dto.EvalActorsResponse.EvalActorDto;
import com.tomatolive.modules.eval.dto.EvalActorsResponse.EvalRiderDto;
import com.tomatolive.modules.eval.service.EvalActorsService;
import com.tomatolive.security.CustomUserDetailsService;
import com.tomatolive.security.JwtAuthenticationFilter;
import com.tomatolive.security.JwtService;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.stream.StreamSupport;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.context.ApplicationContext;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

@WebMvcTest(value = EvalActorsController.class, properties = "app.eval.enabled=true")
@Import({SecurityConfig.class, CorsConfig.class, JwtAuthenticationFilter.class, GlobalExceptionHandler.class})
class EvalActorsControllerEnabledTest {

    @Autowired
    private ApplicationContext applicationContext;

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @MockitoBean
    private EvalActorsService evalActorsService;

    @MockitoBean
    private JwtService jwtService;

    @MockitoBean
    private CustomUserDetailsService userDetailsService;

    @Test
    void controllerBeanIsRegisteredWhenEvalEnabled() {
        assertEquals(1, applicationContext.getBeansOfType(EvalActorsController.class).size());
    }

    @Test
    void unauthenticatedPostSucceedsWithExactResponseContract() throws Exception {
        UUID rider1 = UUID.randomUUID();
        UUID rider2 = UUID.randomUUID();
        UUID restaurant = UUID.randomUUID();
        UUID customer = UUID.randomUUID();

        EvalActorsResponse stub = new EvalActorsResponse(
                List.of(
                        new EvalRiderDto(rider1, "rider-jwt-1", 2),
                        new EvalRiderDto(rider2, "rider-jwt-2", 2)
                ),
                List.of(new EvalActorDto(restaurant, "restaurant-jwt-1")),
                List.of(new EvalActorDto(customer, "customer-jwt-1"))
        );
        when(evalActorsService.provisionActors(any(EvalActorsRequest.class))).thenReturn(stub);

        String body = """
                {
                  "riders": 2,
                  "restaurants": 1,
                  "customers": 1,
                  "near": {"lat": 28.6315, "lng": 77.2167},
                  "rider_capacity": 2
                }
                """;

        MvcResult result = mockMvc.perform(post("/api/eval/actors")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.riders", hasSize(2)))
                .andExpect(jsonPath("$.riders[0].id").value(rider1.toString()))
                .andExpect(jsonPath("$.riders[0].token").value("rider-jwt-1"))
                .andExpect(jsonPath("$.riders[0].capacity").value(2))
                .andExpect(jsonPath("$.riders[1].id").value(rider2.toString()))
                .andExpect(jsonPath("$.riders[1].capacity").value(2))
                .andExpect(jsonPath("$.restaurants", hasSize(1)))
                .andExpect(jsonPath("$.restaurants[0].id").value(restaurant.toString()))
                .andExpect(jsonPath("$.restaurants[0].token").value("restaurant-jwt-1"))
                .andExpect(jsonPath("$.customers", hasSize(1)))
                .andExpect(jsonPath("$.customers[0].id").value(customer.toString()))
                .andExpect(jsonPath("$.customers[0].token").value("customer-jwt-1"))
                .andReturn();

        JsonNode root = objectMapper.readTree(result.getResponse().getContentAsString());
        assertEquals(Set.of("riders", "restaurants", "customers"), fieldNames(root));
        assertEquals(Set.of("id", "token", "capacity"), fieldNames(root.get("riders").get(0)));
        assertEquals(Set.of("id", "token"), fieldNames(root.get("restaurants").get(0)));
        assertEquals(Set.of("id", "token"), fieldNames(root.get("customers").get(0)));

        ArgumentCaptor<EvalActorsRequest> captor = ArgumentCaptor.forClass(EvalActorsRequest.class);
        verify(evalActorsService).provisionActors(captor.capture());
        assertEquals(2, captor.getValue().getRiders());
        assertEquals(1, captor.getValue().getRestaurants());
        assertEquals(1, captor.getValue().getCustomers());
        assertEquals(2, captor.getValue().getRiderCapacity());
        assertEquals(28.6315, captor.getValue().getNear().getLat());
        assertEquals(77.2167, captor.getValue().getNear().getLng());
    }

    @Test
    void omittedRiderCapacityDefaultsToOne() throws Exception {
        when(evalActorsService.provisionActors(any(EvalActorsRequest.class)))
                .thenReturn(new EvalActorsResponse(List.of(), List.of(), List.of()));

        String body = """
                {
                  "riders": 1,
                  "restaurants": 0,
                  "customers": 0,
                  "near": {"lat": 28.6315, "lng": 77.2167}
                }
                """;

        mockMvc.perform(post("/api/eval/actors")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isOk());

        ArgumentCaptor<EvalActorsRequest> captor = ArgumentCaptor.forClass(EvalActorsRequest.class);
        verify(evalActorsService).provisionActors(captor.capture());
        assertEquals(1, captor.getValue().resolvedRiderCapacity());
    }

    @Test
    void negativeCountReturnsBadRequest() throws Exception {
        String body = """
                {
                  "riders": -1,
                  "restaurants": 1,
                  "customers": 1,
                  "near": {"lat": 28.6315, "lng": 77.2167}
                }
                """;

        mockMvc.perform(post("/api/eval/actors")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isBadRequest());

        verifyNoInteractions(evalActorsService);
    }

    @Test
    void oversizedCountReturnsBadRequest() throws Exception {
        String body = """
                {
                  "riders": 1,
                  "restaurants": 1,
                  "customers": 51,
                  "near": {"lat": 28.6315, "lng": 77.2167}
                }
                """;

        mockMvc.perform(post("/api/eval/actors")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isBadRequest());

        verifyNoInteractions(evalActorsService);
    }

    @Test
    void missingNearLocationReturnsBadRequest() throws Exception {
        String body = """
                {
                  "riders": 1,
                  "restaurants": 1,
                  "customers": 1
                }
                """;

        mockMvc.perform(post("/api/eval/actors")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isBadRequest());

        verifyNoInteractions(evalActorsService);
    }

    @Test
    void invalidCoordinatesReturnBadRequest() throws Exception {
        String badLat = """
                {
                  "riders": 1,
                  "restaurants": 1,
                  "customers": 1,
                  "near": {"lat": 91.0, "lng": 77.2167}
                }
                """;
        String badLng = """
                {
                  "riders": 1,
                  "restaurants": 1,
                  "customers": 1,
                  "near": {"lat": 28.6315, "lng": -181.0}
                }
                """;

        mockMvc.perform(post("/api/eval/actors")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(badLat))
                .andExpect(status().isBadRequest());
        mockMvc.perform(post("/api/eval/actors")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(badLng))
                .andExpect(status().isBadRequest());

        verifyNoInteractions(evalActorsService);
    }

    @Test
    void invalidRiderCapacityReturnsBadRequest() throws Exception {
        String zeroCap = """
                {
                  "riders": 1,
                  "restaurants": 0,
                  "customers": 0,
                  "near": {"lat": 28.6315, "lng": 77.2167},
                  "rider_capacity": 0
                }
                """;
        String tooHighCap = """
                {
                  "riders": 1,
                  "restaurants": 0,
                  "customers": 0,
                  "near": {"lat": 28.6315, "lng": 77.2167},
                  "rider_capacity": 21
                }
                """;

        mockMvc.perform(post("/api/eval/actors")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(zeroCap))
                .andExpect(status().isBadRequest());
        mockMvc.perform(post("/api/eval/actors")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(tooHighCap))
                .andExpect(status().isBadRequest());

        verifyNoInteractions(evalActorsService);
    }

    private Set<String> fieldNames(JsonNode node) {
        assertTrue(node.isObject());
        Iterable<String> names = node::fieldNames;
        return StreamSupport.stream(names.spliterator(), false)
                .collect(java.util.stream.Collectors.toSet());
    }
}
