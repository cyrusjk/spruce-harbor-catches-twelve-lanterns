package com.genesys.challenge.api;

import java.time.LocalDate;
import java.util.List;

/**
 * The readings in the window, next to the window itself. The bounds are dates: both days are covered in
 * full, and a caller that omitted from/to is told which day the server chose.
 */
public record MeasurementsResponse(LocalDate from, LocalDate to, List<MeasurementResult> results)
        implements MeasurementQueryResult {
}
