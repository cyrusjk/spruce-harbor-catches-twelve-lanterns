package com.genesys.challenge.api;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * A fresh deployment: the schema exists and the tables are empty. "The latest data" has to mean today,
 * not a window anchored to a reading that does not exist. The clock is fixed, so "today" is a value and
 * not the calendar of the machine running the suite.
 */
@SpringBootTest(properties = "store.load_test_data=false")
@AutoConfigureMockMvc
class EmptyStoreApiTests {

    private static final Instant NOW = Instant.parse("2026-12-01T12:00:00Z");

    @MockitoBean
    private Clock clock;

    @Autowired
    private MockMvc mockMvc;

    @BeforeEach
    void pinTheClock() {
        // the bean is replaced, not wrapped: a fixed instant has to be stubbed onto the mock
        when(clock.instant()).thenReturn(NOW);
        when(clock.getZone()).thenReturn(ZoneOffset.UTC);
    }

    @Test
    void answersForTodayWhenTheStoreHasNoReadings() throws Exception {
        String body = mockMvc.perform(get("/measurements"))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        JsonNode document = new ObjectMapper().readTree(body);

        assertEquals(0, document.get("results").size(), body);
        LocalDate today = LocalDate.ofInstant(NOW, ZoneOffset.UTC);
        assertEquals(today.toString(), document.get("from").asString(), body);
        assertEquals(today.toString(), document.get("to").asString(), body);
    }

    @Test
    void answersNotFoundWhenTheNamedSensorHasNoReading() throws Exception {
        // an empty store has no sensor 1: a named sensor that holds nothing cannot be answered for
        mockMvc.perform(get("/measurements?sensor=1"))
                .andExpect(status().isNotFound());
    }
}
