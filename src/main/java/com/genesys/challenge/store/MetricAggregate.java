package com.genesys.challenge.store;

import java.math.BigDecimal;

/**
 * One aggregated statistic for a (sensor, metric, statistic) that has data in the requested window.
 * The statistic is over readings, not over time — the reporting interval is unknown.
 * <p>
 * {@code metric} is the text the store holds in its column, not a domain type: the application names
 * it, and the API publishes that label.
 */
public record MetricAggregate(int sensor_id, String metric,
                              Aggregation aggregation, BigDecimal value) {
}
