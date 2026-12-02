package com.genesys.challenge.model;

import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.Instant;

import static com.genesys.challenge.model.Measurement.Of.Humidity;
import static com.genesys.challenge.model.Measurement.Of.Pressure;
import static com.genesys.challenge.model.Measurement.Of.Temperature;
import static com.genesys.challenge.model.Measurement.Of.Visibility;
import static com.genesys.challenge.model.Measurement.Of.WindDirection;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The bounds are inclusive and asymmetric: a recorded extreme widens outward, a negative floor
 * widens downward. Both edges of both kinds are asserted here because an off-by-a-margin error is
 * invisible from the middle of a range.
 */
class MeasurementTests {

    @Test
    void acceptsTheWidenedRecordedExtremesInclusive() {
        assertTrue(Temperature.accepts(BigDecimal.valueOf(-98.12)));
        assertTrue(Temperature.accepts(BigDecimal.valueOf(59.4)));
        assertTrue(Pressure.accepts(BigDecimal.valueOf(297)));
        assertTrue(Pressure.accepts(BigDecimal.valueOf(1192.18)));
        assertTrue(Temperature.accepts(BigDecimal.ZERO));
    }

    @Test
    void rejectsOneStepOutsideTheWidenedExtremes() {
        assertFalse(Temperature.accepts(BigDecimal.valueOf(-98.13)));
        assertFalse(Temperature.accepts(BigDecimal.valueOf(59.41)));
        assertFalse(Pressure.accepts(BigDecimal.valueOf(296.99)));
        assertFalse(Pressure.accepts(BigDecimal.valueOf(1192.19)));
    }

    @Test
    void publishesTheBoundsItEnforces() {
        // the numbers themselves, not just a probe of accepts(): this is what a reader and a document
        // show, and an off-by-a-margin in the widening is visible here rather than only at the edge
        assertEquals(0, new BigDecimal("-98.12").compareTo(Temperature.low), Temperature.low.toString());
        assertEquals(0, new BigDecimal("59.40").compareTo(Temperature.high), Temperature.high.toString());
        assertEquals(0, new BigDecimal("297").compareTo(Pressure.low), Pressure.low.toString());
        assertEquals(0, new BigDecimal("1192.18").compareTo(Pressure.high), Pressure.high.toString());
        assertEquals(0, BigDecimal.ZERO.compareTo(Humidity.low), Humidity.low.toString());
        assertEquals(0, new BigDecimal("100").compareTo(Humidity.high), Humidity.high.toString());
    }

    @Test
    void keepsPhysicalLimitsInclusiveAndUnwidened() {
        assertTrue(Humidity.accepts(BigDecimal.ZERO));
        assertTrue(Humidity.accepts(BigDecimal.valueOf(100)));
        assertFalse(Humidity.accepts(BigDecimal.valueOf(-0.1)));
        assertFalse(Humidity.accepts(BigDecimal.valueOf(100.1)));
        // 360 is the same heading as 0, so it is accepted
        assertTrue(WindDirection.accepts(BigDecimal.valueOf(360)));
        assertFalse(WindDirection.accepts(BigDecimal.valueOf(360.1)));
    }

    @Test
    void keepsVisibilityToTheFourDigitCode() {
        // the ICAO code: whole metres, 0000 to 9999, and 9999 means 10 km or more
        assertTrue(Visibility.accepts(BigDecimal.ZERO));
        assertTrue(Visibility.accepts(BigDecimal.valueOf(9999)));
        assertFalse(Visibility.accepts(BigDecimal.valueOf(10000)));
        assertTrue(Visibility.whole);
        // every metric that is not a code keeps its fraction
        assertFalse(Temperature.whole);
        assertEquals(0, new BigDecimal("9999").compareTo(Visibility.high), Visibility.high.toString());
        assertEquals("m", Visibility.unit);
    }

    @Test
    void refusesToBuildFromMissingParts() {
        Instant at = Instant.parse("2026-11-30T10:00:00Z");
        assertThrows(NullPointerException.class, () -> new Measurement(null, 1, BigDecimal.ONE, Temperature));
        assertThrows(NullPointerException.class, () -> new Measurement(at, 1, null, Temperature));
        assertThrows(NullPointerException.class, () -> new Measurement(at, 1, BigDecimal.ONE, null));
    }

    @Test
    void namesTheUnitAndThePartsInOneLine() {
        Measurement reading = new Measurement(Instant.parse("2026-11-30T10:00:00Z"), 7,
                BigDecimal.valueOf(12.5), Temperature);
        String line = reading.toString();
        assertTrue(line.contains("sensor_id=7"), line);
        assertTrue(line.contains("12.5 °C"), line);
        assertTrue(line.contains("recorded_at=2026-11-30T10:00:00Z"), line);
    }
}
