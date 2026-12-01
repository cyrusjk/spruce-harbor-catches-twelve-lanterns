package com.genesys.challenge.api;

import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.Operation;
import io.swagger.v3.oas.models.media.JsonSchema;
import io.swagger.v3.oas.models.media.Schema;
import io.swagger.v3.oas.models.media.StringSchema;
import io.swagger.v3.oas.models.parameters.Parameter;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The customizers called directly on hand-built documents: the guards that keep a missing schema or a
 * parameter of an unexpected shape from throwing belong to this code, and the document test only ever
 * sees the shapes springdoc actually produces.
 */
class OpenApiConfigurationTests {

    private final OpenApiConfiguration configuration = new OpenApiConfiguration();

    @Test
    void addsTheAllowedValuesToAQueryParameterOfEachKind() {
        Operation operation = new Operation().parameters(List.of(
                repeatable("type"), repeatable("aggregation")));

        configuration.requestParameterValues().customize(operation, null);

        assertEquals(List.of("temperature", "pressure", "humidity", "wind_speed", "wind_direction",
                        "precipitation", "clouds", "visibility"),
                operation.getParameters().get(0).getSchema().getItems().getEnum());
        assertEquals(List.of("min", "max", "sum", "average"),
                operation.getParameters().get(1).getSchema().getItems().getEnum());
    }

    @Test
    void ignoresAnOperationWithoutParametersAndAParameterItDoesNotOwn() {
        Operation bare = new Operation();
        configuration.requestParameterValues().customize(bare, null);
        assertNull(bare.getParameters());

        Operation other = new Operation().parameters(List.of(new Parameter().name("sensor")
                .schema(new Schema<>().type("integer"))));
        configuration.requestParameterValues().customize(other, null);
        assertNull(other.getParameters().get(0).getSchema().getEnum());
    }

    @Test
    void leavesASchemaItCannotAddressAlone() {
        // an items schema that is not a JsonSchema, and a parameter without a schema at all
        Operation odd = new Operation().parameters(List.of(
                new Parameter().name("type").schema(new Schema<>().type("array").items(new StringSchema())),
                new Parameter().name("type")));
        configuration.requestParameterValues().customize(odd, null);
        assertNull(odd.getParameters().get(0).getSchema().getItems().getEnum());
    }

    @Test
    void leavesADocumentWithoutComponentsAlone() {
        OpenAPI document = new OpenAPI();
        configuration.bodySchemaValues().customise(document);
        assertNull(document.getComponents());
    }

    @Test
    void leavesADocumentWithUnrelatedSchemasAlone() {
        OpenAPI document = new OpenAPI();
        document.components(new io.swagger.v3.oas.models.Components()
                .addSchemas("Other", new StringSchema()));
        configuration.bodySchemaValues().customise(document);
        assertTrue(document.getComponents().getSchemas().get("Other") instanceof StringSchema);
    }

    @Test
    void dropsTheServerUrlTheRequestImplied() {
        OpenAPI document = new OpenAPI().servers(List.of(new io.swagger.v3.oas.models.servers.Server()
                .url("http://localhost")));
        configuration.withoutServerUrl().customise(document);
        assertNull(document.getServers());
    }

    private static Parameter repeatable(String name) {
        Schema<Object> items = new JsonSchema();
        return new Parameter().name(name).schema(new Schema<>().type("array").items(items));
    }
}
