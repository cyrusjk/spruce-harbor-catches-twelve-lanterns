package com.genesys.challenge.api;

import com.genesys.challenge.model.Measurement;
import com.genesys.challenge.store.Aggregation;
import com.genesys.challenge.store.Store;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.web.servlet.MockMvc;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Generates the served OpenAPI document for {@code updateOpenApi} and asserts the part reflection
 * cannot infer: the allowed values, which a customizer copies from the enums that validate them.
 */
@SpringBootTest
@AutoConfigureMockMvc
class OpenApiDocumentTests {

    private static final List<String> METRICS =
            Arrays.stream(Measurement.Of.values()).map(of -> of.label).toList();

    private static final List<String> STATISTICS =
            Arrays.stream(Aggregation.values()).map(aggregation -> aggregation.label).toList();

    @Autowired
    private MockMvc mockMvc;

    /** Where build.gradle's generateOpenApi task expects it; a Test task runs in the project directory. */
    private static final Path OUTPUT = Path.of("build", "openapi", "openapi.json");

    @Test
    void writesTheApiDocument() throws Exception {
        byte[] served = mockMvc.perform(get("/v3/api-docs"))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsByteArray();
        JsonNode document = new ObjectMapper().readTree(served);

        assertEnum(parameter(document, "type"), METRICS);
        assertEnum(parameter(document, "aggregation"), STATISTICS);
        assertEnum(property(document, "InputMeasurement", "type"), METRICS);
        assertEnum(property(document, "AggregateResult", "metric"), METRICS);
        assertEnum(property(document, "AggregateResult", "statistic"), STATISTICS);
        // a committed copy must not claim a host; the served document otherwise names the caller's
        assertNull(document.get("servers"), "servers");

        Files.createDirectories(OUTPUT.getParent());
        // springdoc serves one line; indent it so the committed copy is reviewable, with a fixed
        // separator so the bytes are identical on every machine
        Files.writeString(OUTPUT, document.toPrettyString() + "\n", StandardCharsets.UTF_8);
    }

    /** A repeatable parameter declares its allowed values on the items, not on the array. */
    private static JsonNode parameter(JsonNode document, String name) {
        for (JsonNode parameter : document.get("paths").get("/measurements/aggregate").get("get").get("parameters")) {
            if (name.equals(parameter.get("name").asString())) {
                return parameter.get("schema").get("items");
            }
        }
        throw new AssertionError("no " + name + " parameter in the document");
    }

    private static JsonNode property(JsonNode document, String schema, String field) {
        return document.get("components").get("schemas").get(schema).get("properties").get(field);
    }

    private static void assertEnum(JsonNode schema, List<String> expected) {
        JsonNode values = schema.get("enum");
        if (null == values) {
            throw new AssertionError("no allowed values in " + schema);
        }
        assertEquals(expected, values.values().stream().map(JsonNode::asString).toList(),
                "allowed values of " + schema.get("description"));
    }
}