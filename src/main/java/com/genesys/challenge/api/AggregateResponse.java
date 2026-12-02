package com.genesys.challenge.api;

import java.time.LocalDate;
import java.util.List;

/**
 * One statistic per (sensor, metric) with data in the range, next to the range itself: a caller that
 * asked for no statistic gets the average, and the bounds say which days it covers. The bounds are
 * dates: both days are covered in full.
 */
public record AggregateResponse(LocalDate from, LocalDate to, List<AggregateResult> results)
        implements MeasurementQueryResult {
}
