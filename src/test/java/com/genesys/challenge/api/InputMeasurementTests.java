package com.genesys.challenge.api;

import com.genesys.challenge.model.Measurement;
import io.swagger.v3.oas.annotations.media.Schema;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The field rules of the request body, with no web context and a pinned clock: every rejection is one
 * call, and the boundary of the clock-skew allowance can be tested exactly instead of a minute away.
 */
class InputMeasurementTests {

    private static final Instant NOW = Instant.parse("2026-12-01T12:00:00Z");
    private static final Clock CLOCK = Clock.fixed(NOW, ZoneOffset.UTC);

    @Test
    void resolvesTheTypeAndBuildsTheModel() {
        Measurement stored = new InputMeasurement(7, "Temperature", new BigDecimal("12.5"), NOW).toMeasurement(CLOCK);
        assertEquals(7, stored.sensor_id());
        assertEquals(Measurement.Of.Temperature, stored.of());
        assertEquals(new BigDecimal("12.5"), stored.value());
        assertEquals(NOW, stored.recorded_at());
        // nothing store-owned is set here: the model carries no id
    }

    @Test
    void matchesTheTypeLabelIgnoringCase() {
        assertEquals(Measurement.Of.Humidity,
                new InputMeasurement(1, "HUMIDITY", BigDecimal.ONE, NOW).toMeasurement(CLOCK).of());
    }

    @Test
    void rejectsANegativeSensor() {
        assertRejected(reading(-1, "temperature", "1.2", NOW), "sensor must be zero or greater, but was -1");
    }

    @Test
    void rejectsAMissingRecordedAt() {
        assertRejected(new InputMeasurement(1, "temperature", BigDecimal.ONE, null),
                "recorded_at date time value is required");
    }

    @Test
    void acceptsAReadingExactlyAtTheClockSkewLimit() {
        new InputMeasurement(1, "temperature", BigDecimal.ONE, NOW.plusSeconds(60)).toMeasurement(CLOCK);
    }

    @Test
    void rejectsAReadingOneSecondBeyondTheClockSkewLimit() {
        assertRejected(reading(1, "temperature", "1.2", NOW.plusSeconds(61)),
                "recorded_at cannot be more than a minute in the future");
    }

    @Test
    void acceptsAnInstantToTheMillisecond() {
        // the finest instant the API keeps, and what the duplicate rule keys on
        new InputMeasurement(1, "temperature", BigDecimal.ONE, NOW.plusMillis(1)).toMeasurement(CLOCK);
    }

    @Test
    void truncatesAnInstantFinerThanAMillisecond() {
        // the store keeps milliseconds, so finer input is cut to the millisecond rather than carried:
        // two readings 700 ns apart are one reading, filed at the instant the caller asked for
        assertEquals(NOW.plusMillis(1),
                reading(1, "temperature", "1.2", NOW.plusNanos(1_000_999)).toMeasurement(CLOCK).recorded_at());
        assertEquals(NOW, reading(1, "temperature", "1.2", NOW.plusNanos(999_999)).toMeasurement(CLOCK).recorded_at());
    }

    @Test
    void rejectsAMissingValue() {
        assertRejected(new InputMeasurement(1, "temperature", null, NOW), "measurement value is required");
    }

    @Test
    void acceptsAValueAtTheColumnScale() {
        // six places is coordinate-grade: 1e-6 degree is 0.11 m, and no metric resolves finer
        new InputMeasurement(1, "temperature", new BigDecimal("1.234567"), NOW).toMeasurement(CLOCK);
    }

    @Test
    void rejectsAValueFinerThanTheColumn() {
        assertRejected(reading(1, "temperature", "1.2345678", NOW),
                "value is recorded to at most 6 decimal places, but was 1.2345678");
    }

    @Test
    void acceptsAValueWhoseTrailingZerosExceedSixDecimals() {
        // 1.0000000 is the same number as 1.0; the check is on significant decimals, not on the text
        new InputMeasurement(1, "temperature", new BigDecimal("1.0000000"), NOW).toMeasurement(CLOCK);
    }

    @Test
    void rejectsABlankType() {
        assertRejected(reading(1, "   ", "1.2", NOW), "measurement type is required");
    }

    @Test
    void rejectsAMissingType() {
        assertRejected(new InputMeasurement(1, null, BigDecimal.ONE, NOW), "measurement type is required");
    }

    @Test
    void rejectsAnUnknownType() {
        assertRejected(reading(1, "smog", "1", NOW), "type must be one of " + Measurement.Of.LABELS + ", not 'smog'");
    }

    @Test
    void rejectsAnOutOfRangeValue() {
        assertRejected(reading(1, "temperature", "100", NOW),
                "value for temperature must be between -98.12 and 59.4 °C, but was 100");
    }

    @Test
    void rejectsAValueBelowThePressureFloor() {
        // 330 hPa widened 10% outward is 297; below that is not a surface pressure
        assertRejected(reading(1, "pressure", "296.9", NOW),
                "value for pressure must be between 297 and 1192.18 hPa, but was 296.9");
    }

    @Test
    void acceptsAVisibilityCode() {
        // the ICAO code: whole metres, 9999 meaning 10 km or more
        new InputMeasurement(1, "visibility", new BigDecimal("9999"), NOW).toMeasurement(CLOCK);
        new InputMeasurement(1, "visibility", BigDecimal.ZERO, NOW).toMeasurement(CLOCK);
    }

    @Test
    void rejectsAVisibilityBeyondTheCode() {
        assertRejected(reading(1, "visibility", "10000", NOW),
                "value for visibility must be between 0 and 9999 m, but was 10000");
    }

    @Test
    void rejectsAVisibilityInWholeMetresOnly() {
        // the code has no fractional digit, so 800.5 m is not something it can say
        assertRejected(reading(1, "visibility", "800.5", NOW),
                "value for visibility must be a whole number of m, but was 800.5");
    }

    @Test
    void publishesTheUnitOfEveryMetricInTheDocument() throws Exception {
        // the document is where a caller learns the unit of a value, so a metric whose unit changed has
        // to appear there with its new one: this holds the written-out sentence to the enum it stands for
        for (Measurement.Of metric : Measurement.Of.values()) {
            assertTrue(Measurement.Of.UNITS.contains(metric.label + " " + metric.unit),
                    metric.label + " is missing from " + Measurement.Of.UNITS);
        }
        // a record component's annotation lands on its field, which is where the document reads it
        String description = InputMeasurement.class.getDeclaredField("value")
                .getAnnotation(Schema.class).description();
        assertTrue(description.contains(Measurement.Of.UNITS), description);
        assertTrue(description.contains("whole metres"), description);
    }

    private static void assertRejected(InputMeasurement body, String detail) {
        ResponseStatusException rejection = assertThrows(ResponseStatusException.class, () -> body.toMeasurement(CLOCK));
        assertEquals(HttpStatus.BAD_REQUEST, rejection.getStatusCode());
        assertEquals(detail, rejection.getReason());
    }

    private static InputMeasurement reading(int sensor, String type, String value, Instant recordedAt) {
        return new InputMeasurement(sensor, type, new BigDecimal(value), recordedAt);
    }
}
