package com.genesys.challenge.api;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.web.servlet.MockMvc;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * A fresh deployment: the schema exists and the tables are empty. The latest-values answer has to be an
 * empty list on this state — no reading exists to name, so no series has a value.
 */
@SpringBootTest(properties = "store.load_test_data=false")
@AutoConfigureMockMvc
class EmptyStoreApiTests {

    @Autowired
    private MockMvc mockMvc;

    @Test
    void answersWithNoSeriesWhenTheStoreHasNoReadings() throws Exception {
        String body = mockMvc.perform(get("/measurements"))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        JsonNode document = new ObjectMapper().readTree(body);

        assertEquals(0, document.get("results").size(), body);
        // there is no window to report: the answer is the series and nothing else
        assertNull(document.get("from"), body);
    }

    @Test
    void answersNotFoundWhenTheNamedSensorHasNoReading() throws Exception {
        // an empty store has no sensor 1: a named sensor that holds nothing cannot be answered for
        mockMvc.perform(get("/measurements?sensor=1"))
                .andExpect(status().isNotFound());
    }
}
