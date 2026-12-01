package com.genesys.challenge.api;

import java.math.BigDecimal;

/**
 * Wire representation of one aggregate row. Deliberately independent of the model and the schema:
 * renaming a column or an enum constant must not change this contract. The statistic is part of the
 * row because three different requests can otherwise produce the same JSON.
 */
public record AggregateResult(int sensor, String metric, String statistic, BigDecimal value) {
}
