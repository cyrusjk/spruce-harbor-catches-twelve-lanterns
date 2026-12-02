package com.genesys.challenge.api;

import tools.jackson.databind.annotation.JsonDeserialize;
import com.genesys.challenge.model.Measurement;
import io.swagger.v3.oas.annotations.media.Schema;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;

/**
 * Request body for recording a measurement. Its vocabulary is the API's: {@code type} is the
 * published label. There is no id field — the store assigns it.
 */
@Slf4j
public record InputMeasurement(
        @Schema(description = "Sensor that took the reading; a JSON integer, zero or greater",
                requiredMode = Schema.RequiredMode.REQUIRED)
        int sensor,
        @Schema(description = "Metric name", requiredMode = Schema.RequiredMode.REQUIRED)
        String type,
        // VALUE_DECIMALS and Of.UNITS are compile-time constants, so the published description cannot
        // drift from the unit each metric is stored in
        @Schema(description = "Value in the metric's own unit (" + Measurement.Of.UNITS + "), a JSON "
                + "number at most " + VALUE_DECIMALS + " decimal places; visibility is whole metres, "
                + "where 9999 means 10 km or more",
                requiredMode = Schema.RequiredMode.REQUIRED)
        BigDecimal value,
        // text only: the number 1700000000 is an epoch Jackson would accept, and 1970-01-20 is not what
        // the caller meant to record
        @JsonDeserialize(using = StrictInstantDeserializer.class)
        @Schema(description = "When the reading was taken, as an ISO-8601 instant; not in the future",
                requiredMode = Schema.RequiredMode.REQUIRED)
        Instant recorded_at) {

    /**
     * How far ahead of the server clock a sensor may report. Sensors drift and their clocks are not
     * synchronised with this host, so a little lead is honest data; a wider lead is a bad clock.
     */
    private static final Duration CLOCK_SKEW = Duration.ofMinutes(1);

    /**
     * Decimal places measurement_value holds: DECIMAL(12, 6). One column carries every metric, so the
     * scale is set by the most demanding of them, not the coarsest — 1e-6 degree is 0.11 m. Public
     * because the controller quotes it in the published document.
     */
    public static final int VALUE_DECIMALS = 6;

    /**
     * The epoch. No observation predates it, and refusing anything older keeps every accepted instant
     * far inside the range of any JDBC timestamp type — an {@code Instant} outside that range throws
     * on the way to the column, which is a 500 from the store rather than a 400 naming the field.
     */
    static final Instant EARLIEST = Instant.EPOCH;

    /**
     * The model to store, or a 400 naming the first rule this body breaks.
     * <p>
     * {@code recorded_at} is the one field adjusted rather than refused: its fraction is cut to the
     * millisecond the store keeps.
     * <p>
     * Each rejection logs the body it refused; the error advice logs the reason alone.
     */
    Measurement toMeasurement(Clock clock) {
        if (sensor < 0) {
            throw reject("sensor must be zero or greater, but was " + sensor);
        }
        if (null == recorded_at) {
            throw reject("recorded_at date time value is required");
        }
        // truncated, not rounded: a millisecond is what the store keeps and what the duplicate rule
        // keys on, so the instant filed is the one the caller asked for floored, never a neighbouring one
        Instant at = recorded_at.truncatedTo(ChronoUnit.MILLIS);
        if (at.isAfter(Instant.now(clock).plus(CLOCK_SKEW))) {
            throw reject("recorded_at cannot be more than a minute in the future");
        }
        if (at.isBefore(EARLIEST)) {
            throw reject("recorded_at must not be before " + EARLIEST);
        }
        if (null == value) {
            throw reject("measurement value is required");
        }
        // the scale of the significant digits: 1.00000 is 1.0, and the column holds it exactly
        if (value.stripTrailingZeros().scale() > VALUE_DECIMALS) {
            throw reject("value is recorded to at most " + VALUE_DECIMALS + " decimal places, but was "
                    + value.toPlainString());
        }
        if (null == type || type.isBlank()) {
            throw reject("measurement type is required");
        }
        Measurement.Of of = Measurement.Of.byLabel(type)
                .orElseThrow(() -> reject("type must be one of " + Measurement.Of.LABELS
                        + ", not '" + type + "'"));
        if (!of.accepts(value)) {
            throw reject("value for " + of.label + " must be between "
                    + of.low.stripTrailingZeros().toPlainString() + " and "
                    + of.high.stripTrailingZeros().toPlainString() + " " + of.unit
                    + ", but was " + value.stripTrailingZeros().toPlainString());
        }
        // a code, not a measurement: the ICAO visibility is four digits of whole metres, and 800.5 m
        // is not a value the code can carry
        if (of.whole && value.stripTrailingZeros().scale() > 0) {
            throw reject("value for " + of.label + " must be a whole number of " + of.unit
                    + ", but was " + value.toPlainString());
        }
        // the value keeps the shape it arrived in: the column's scale is a store's configuration,
        // not something this record should guess at
        return new Measurement(at, sensor, value, of);
    }

    private ResponseStatusException reject(String detail) {
        log.warn("rejected {}: {}", detail, this);
        return new ResponseStatusException(HttpStatus.BAD_REQUEST, detail);
    }
}
