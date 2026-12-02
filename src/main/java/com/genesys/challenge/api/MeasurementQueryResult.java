package com.genesys.challenge.api;

/**
 * The two answers {@code GET /measurements} can give, so one handler can return either without
 * pretending they are one type: the latest values of the series a query selects, or a statistic of
 * them over a date range.
 */
public sealed interface MeasurementQueryResult permits MeasurementsResponse, AggregateResponse {
}
