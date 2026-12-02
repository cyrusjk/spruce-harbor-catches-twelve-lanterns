package com.genesys.challenge.api;

import com.genesys.challenge.model.Measurement;
import com.genesys.challenge.store.Aggregation;
import com.genesys.challenge.store.Store;
import io.swagger.v3.oas.annotations.OpenAPIDefinition;
import io.swagger.v3.oas.annotations.info.Info;
import io.swagger.v3.oas.models.media.JsonSchema;
import io.swagger.v3.oas.models.media.Schema;
import io.swagger.v3.oas.models.parameters.Parameter;
import org.springdoc.core.customizers.OpenApiCustomizer;
import org.springdoc.core.customizers.OperationCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.util.ArrayList;
import java.util.List;

/**
 * Fills the allowed values of the query parameters and body fields from the enums that actually
 * resolve them, so the published document cannot list a metric or a statistic the API would reject.
 */
@Configuration
@OpenAPIDefinition(info = @Info(
        title = "Weather Metrics Service",
        version = "1.0",
        description = "Receives weather measurements from sensors and aggregates them by sensor and metric."))
class OpenApiConfiguration {

    @Bean
    OperationCustomizer requestParameterValues() {
        return (operation, handlerMethod) -> {
            if (null == operation.getParameters()) {
                return operation;
            }
            for (Parameter parameter : operation.getParameters()) {
                if ("type".equals(parameter.getName())) {
                    setEnum(parameter, Measurement.Of.LABELS);
                } else if ("aggregation".equals(parameter.getName())) {
                    setEnum(parameter, Aggregation.LABELS);
                }
            }
            return operation;
        };
    }

    /** A repeatable parameter is an array, and the allowed values belong to its items, not to the array. */
    private static void setEnum(Parameter parameter, List<String> values) {
        Schema<?> schema = parameter.getSchema();
        if (null == schema) {
            return;
        }
        if ("array".equals(schema.getType()) && null != schema.getItems()) {
            schema = schema.getItems();
        }
        setEnum(schema, values);
    }

    /** springdoc builds every property and item schema as a JsonSchema, whose enum is a List<Object>. */
    private static void setEnum(Schema<?> schema, List<String> values) {
        if (schema instanceof JsonSchema jsonSchema) {
            jsonSchema.setEnum(new ArrayList<Object>(values));
        }
    }

    @Bean
    OpenApiCustomizer bodySchemaValues() {
        return openApi -> {
            if (null == openApi.getComponents() || null == openApi.getComponents().getSchemas()) {
                return;
            }
            setEnum(openApi, "InputMeasurement", "type", Measurement.Of.LABELS);
            setEnum(openApi, "MeasurementResult", "type", Measurement.Of.LABELS);
            setEnum(openApi, "AggregateResult", "metric", Measurement.Of.LABELS);
            setEnum(openApi, "AggregateResult", "statistic", Aggregation.LABELS);
        };
    }

    /** The served document names the request's host; a copy committed to the repo must not claim one. */
    @Bean
    OpenApiCustomizer withoutServerUrl() {
        return openApi -> openApi.setServers(null);
    }

    private static void setEnum(io.swagger.v3.oas.models.OpenAPI openApi,
                                String schemaName, String property, List<String> values) {
        Schema<?> schema = openApi.getComponents().getSchemas().get(schemaName);
        if (null == schema || null == schema.getProperties()) {
            return;
        }
        setEnum(schema.getProperties().get(property), values);
    }
}