package com.genesys.challenge.api;

import io.swagger.v3.oas.annotations.media.Schema;

import java.math.BigDecimal;
import java.time.Instant;

/**
 * Wire representation of one stored reading. Deliberately independent of the model and the schema, and
 * it speaks the same vocabulary as the POST body — {@code sensor}, {@code type}, {@code value},
 * {@code recorded_at} — so a reading the API lists can be posted back unchanged.
 */
public record MeasurementResult(
        @Schema(description = "Sensor that took the reading", requiredMode = Schema.RequiredMode.REQUIRED)
        int sensor,
        @Schema(description = "Metric name", requiredMode = Schema.RequiredMode.REQUIRED)
        String type,
        @Schema(description = "Value in the metric's own unit", requiredMode = Schema.RequiredMode.REQUIRED)
        BigDecimal value,
        @Schema(description = "When the reading was taken", requiredMode = Schema.RequiredMode.REQUIRED)
        Instant recorded_at) {
}
