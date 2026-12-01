package com.genesys.challenge;

import com.genesys.challenge.api.InputMeasurement;
import org.junit.jupiter.api.Test;
import org.springframework.boot.jackson.autoconfigure.JsonMapperBuilderCustomizer;
import tools.jackson.databind.exc.MismatchedInputException;
import tools.jackson.databind.json.JsonMapper;

import java.time.Instant;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * The mapper rules on their own, without a Spring context: what the application refuses has to be refused
 * by the customizer this class publishes and the deserializer the request record names, not by something a
 * test context happens to configure.
 */
class StrictJsonConfigurationTests {

    private static JsonMapper mapper() {
        JsonMapperBuilderCustomizer customizer = new StrictJsonConfiguration().refuseValuesOfTheWrongJsonType();
        JsonMapper.Builder builder = JsonMapper.builder();
        customizer.customize(builder);
        return builder.build();
    }

    @Test
    void refusesAQuotedNumberAndAnEpochTimestamp() {
        JsonMapper mapper = mapper();

        // the customizer: an integer field does not read quoted text
        assertThrows(MismatchedInputException.class, () -> mapper.readValue("""
                {"sensor":"7","type":"clouds","value":1,"recorded_at":"2026-11-30T10:00:00Z"}""",
                InputMeasurement.class));

        // the deserializer on the field: a bare number would otherwise be read as an epoch
        assertThrows(MismatchedInputException.class, () -> mapper.readValue("""
                {"sensor":7,"type":"clouds","value":1,"recorded_at":1700000000}""",
                InputMeasurement.class));
    }

    @Test
    void readsTheTypesTheFieldsDeclare() {
        InputMeasurement body = mapper().readValue("""
                {"sensor":7,"type":"clouds","value":12.5,"recorded_at":"2026-11-30T10:00:00Z"}""",
                InputMeasurement.class);

        assertEquals(7, body.sensor());
        assertEquals(Instant.parse("2026-11-30T10:00:00Z"), body.recorded_at());
    }
}
