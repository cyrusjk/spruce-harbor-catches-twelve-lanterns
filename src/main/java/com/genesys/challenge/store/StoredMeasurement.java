package com.genesys.challenge.store;

import java.math.BigDecimal;
import java.time.Instant;

/**
 * One reading as the store holds it. The metric is the text in the column, not a domain type: the
 * application owns the vocabulary and names it before answering a caller.
 */
public record StoredMeasurement(Instant recorded_at, int sensor_id, BigDecimal value, String metric) {
}
