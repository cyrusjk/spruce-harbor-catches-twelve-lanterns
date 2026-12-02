package com.genesys.challenge.api;

import java.time.LocalDate;
import java.util.List;

/**
 * The window the answer covers, next to the rows themselves. A caller that omitted from/to is told
 * which window the server chose and can tell an empty window from a wrong one. The bounds are dates:
 * both days are covered in full.
 */
public record AggregateResponse(LocalDate from, LocalDate to, List<AggregateResult> results)
        implements MeasurementQueryResult {
}
