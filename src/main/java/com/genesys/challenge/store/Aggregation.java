package com.genesys.challenge.store;

import java.util.Arrays;
import java.util.List;
import java.util.Optional;

/**
 * The statistic an aggregate reports. A store must compute every one of these over the stored
 * readings, never over elapsed time: the reporting interval is unknown and differs per sensor, so
 * Average is the mean of the stored values (a station reporting twice as often counts twice) and Sum
 * adds readings, not time. Do not resample or weight.
 */
public enum Aggregation {
    Minimum("min"),
    Maximum("max"),
    Sum("sum"),
    Average("average");

    /** Name this statistic is published under; the enum constant name is internal. */
    public final String label;

    /** Every published label, in declaration order: the accepted values. */
    public static final List<String> LABELS =
            Arrays.stream(values()).map(known -> known.label).toList();

    Aggregation(String label) {
        this.label = label;
    }

    /** The constant published under this label, matched ignoring case; empty when there is none. */
    public static Optional<Aggregation> byLabel(String label) {
        return Arrays.stream(values()).filter(a -> a.label.equalsIgnoreCase(label)).findFirst();
    }
}
