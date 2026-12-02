package com.genesys.challenge.model;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

/**
 * A single observation: the value of one metric at the instant recorded_at. A reading has no
 * duration and no interval — the next one for the same sensor may arrive seconds later, a month
 * later, or never — so no rate, cadence or gap may be inferred from the distance between two rows.
 * <p>
 * Nothing store-specific lives here: no id, no mapping annotations. The store owns the
 * columns and returns the id from {@link com.genesys.challenge.store.Store#add}; the table and column
 * names are spelled in the SQL of the implementation that uses them.
 */
public record Measurement(Instant recorded_at, int sensor_id, BigDecimal value, Of of) {

    public Measurement {
        Objects.requireNonNull(recorded_at, "recorded_at");
        Objects.requireNonNull(value, "value");
        Objects.requireNonNull(of, "of");
    }

    /** Single line for logs and error messages; includes the unit the raw value is in. */
    @Override
    public String toString() {
        return "Measurement[sensor_id=%d, of=%s, value=%s %s, recorded_at=%s]"
                .formatted(sensor_id, of, value, of.unit, recorded_at);
    }

    /**
     * Bounds: recorded extremes widened 10% outward at each end; percentage metrics and compass
     * degrees are physical limits and are not widened. Every bound is inclusive. Visibility is
     * neither: it is the ICAO code, four digits of whole metres, so its ceiling is the code's own
     * maximum rather than a sighting record.
     * <pre>
     * temperature     -89.2 °C   Vostok, Antarctica, 1983
     *                 +54.0 °C   Death Valley, 2013 (the 1913 Furnace Creek 56.7 °C is disputed)
     * pressure        330 hPa    Everest summit, station pressure (not the 870 hPa sea-level record)
     *                 1083.8 hPa Agata, Siberia, 1968
     * wind speed      0 kph      calm
     *                 407 kph    Barrow Island, 1996 gust
     * precipitation   0 mm/hr    dry
     *                 1872 mm/hr WMO 1-minute record, as an hourly rate at an instant
     * visibility      0 m        nothing sighted
     *                 9999 m     "10 km or more", the code's maximum, not a measurement of 10 km
     * </pre>
     * These are observation records, not physical limits: absolute zero (-273.15 °C) is far wider.
     */
    public enum Of {
        Temperature("°C", "temperature", widened(-89.2, 54.0)),
        Pressure("hPa", "pressure", widened(330, 1083.8)),
        /* Relative humidity. The percentage is the SI-coherent form of a ratio, and 0-100 is the
         * whole range. An absolute concentration would be g/m³ and could never reach 100. */
        Humidity("%", "humidity", fixed(0, 100)),
        WindSpeed("kph", "wind_speed", widened(0, 407)),
        WindDirection("deg", "wind_direction", fixed(0, 360)), // compass degrees, 360 == 0
        Precipitation("mm/hr", "precipitation", widened(0, 1872)),
        Clouds("%", "clouds", fixed(0, 100)),              // percent, so 0-100 is the limit
        /* ICAO visibility: four digits of metres, 9999 meaning 10 km or more. The rest of the world
         * reports it this way, so the metric is published the same way rather than as a percentage
         * of somebody's idea of a clear sky. Whole metres, because the code is whole metres. */
        Visibility("m", "visibility", digits(0, 9999));

        /** Unit of the type, for display. */
        public final String unit;

        /** Name this type is published under; the enum constant name is internal. */
        public final String label;

        /**
         * Inclusive bounds in {@link #unit}. Fields, so a test asserts the number a metric allows
         * instead of probing {@link #accepts} from both sides.
         */
        public final BigDecimal low;

        public final BigDecimal high;

        /** True when the metric is published in whole units: a code, not a measurement of a fraction. */
        public final boolean whole;

        /**
         * Every published label, in declaration order. One list, so a message that names the accepted
         * values and the document that publishes them cannot drift apart.
         */
        public static final List<String> LABELS =
                Arrays.stream(values()).map(known -> known.label).toList();

        /**
         * The unit of every published metric, as the document states it. Written out rather than
         * collected from {@link #values()}, because an annotation needs a compile-time constant; a test
         * holds it to the enum, so a changed unit cannot leave the published document behind.
         */
        public static final String UNITS = "temperature °C, humidity %, pressure hPa, wind_speed kph, "
                + "wind_direction deg, precipitation mm/hr, clouds %, visibility m";

        Of(String unit, String label, Bounds bounds) {
            this.unit = unit;
            this.label = label;
            this.low = bounds.low();
            this.high = bounds.high();
            this.whole = bounds.whole();
        }

        /** False when the value is outside what this metric can physically be. */
        public boolean accepts(BigDecimal value) {
            return value.compareTo(low) >= 0 && value.compareTo(high) <= 0;
        }

        /** The constant published under this label, matched ignoring case; empty when there is none. */
        public static Optional<Of> byLabel(String label) {
            return Arrays.stream(values()).filter(of -> of.label.equalsIgnoreCase(label)).findFirst();
        }

        /** A bound the metric cannot exceed, such as a percentage. */
        private static Bounds fixed(int low, int high) {
            return new Bounds(BigDecimal.valueOf(low), BigDecimal.valueOf(high), false);
        }

        /** A fixed four-digit range whose values are whole units, such as the ICAO visibility code. */
        private static Bounds digits(int low, int high) {
            return new Bounds(BigDecimal.valueOf(low), BigDecimal.valueOf(high), true);
        }

        /** An observed extreme widened 10% outward; a negative low widens downward, not upward. */
        private static Bounds widened(double low, double high) {
            BigDecimal margin = BigDecimal.valueOf(0.10);
            BigDecimal from = BigDecimal.valueOf(low);
            BigDecimal floor = from.signum() < 0
                    ? from.multiply(BigDecimal.ONE.add(margin))
                    : from.multiply(BigDecimal.ONE.subtract(margin));
            BigDecimal ceiling = BigDecimal.valueOf(high).multiply(BigDecimal.ONE.add(margin));
            return new Bounds(floor, ceiling, false);
        }

        private record Bounds(BigDecimal low, BigDecimal high, boolean whole) {
        }
    }
}
