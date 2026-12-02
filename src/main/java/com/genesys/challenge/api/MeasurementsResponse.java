package com.genesys.challenge.api;

import java.util.List;

/**
 * The latest value of every (sensor, metric) the query selects: one row per series, the newest reading
 * of it, with the instant that reading was taken. No window is involved, so the envelope carries none —
 * {@code recorded_at} on each row is what says when the value is from.
 */
public record MeasurementsResponse(List<MeasurementResult> results) implements MeasurementQueryResult {
}
