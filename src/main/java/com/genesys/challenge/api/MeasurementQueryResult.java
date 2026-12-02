package com.genesys.challenge.api;

/**
 * What one query of the collection answers with: the readings in the window, or a statistic per
 * (sensor, metric). A sum, not a container — exactly one of the two is ever returned, chosen by
 * whether the caller named an {@code aggregation}, and both carry the window that was used.
 * <p>
 * Sealed so the choice is visible to the compiler: a caller can switch over the two cases with no
 * default, and a third shape cannot escape {@link MeasurementController#measurements}. The wire form
 * is still the concrete record, so this type adds no envelope and no discriminator; the published
 * document names both alternatives with {@code @Schema(oneOf = …)}.
 */
public sealed interface MeasurementQueryResult permits MeasurementsResponse, AggregateResponse {
}
