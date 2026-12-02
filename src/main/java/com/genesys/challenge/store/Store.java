package com.genesys.challenge.store;

import com.genesys.challenge.model.Measurement;

import java.time.Instant;
import java.util.Collection;
import java.util.List;

/**
 * Readings in, aggregates out. Every method must state an outcome, never a mechanism: no JDBC, Spring
 * or vendor type may appear in a signature, and a failure must be reported as one of the exceptions
 * below — never as a vendor exception, never as a smaller answer.
 * <p>
 * Keep the stored instants exactly as they arrive: the application converts the days a caller asks for
 * to a half-open instant range, and truncates {@code recorded_at} to the millisecond before it calls.
 * Do not round or re-zone.
 */
public interface Store {

    /**
     * Record a new measurement.
     * <p>
     * Do not update: when a reading for the same sensor, type and recorded_at exists, report
     * {@link AlreadyExistsException} — never overwrite, and never let a driver or framework exception
     * escape.
     *
     * @param measurement the measurement to record
     * @return the id the store assigned to the new row
     * @throws AlreadyExistsException when a reading for this sensor, type and recorded_at already exists
     * @throws CorruptDataException   when the store cannot read back what it just wrote
     * @throws FailureException       when the store cannot record for a reason no retry will fix
     * @throws TransientException     when the store cannot be reached; the same call may succeed
     */
    int add(Measurement measurement);

    /** {@link #add} throws this when a reading for this sensor, type and recorded_at already exists. */
    class AlreadyExistsException extends RuntimeException {

        public AlreadyExistsException(Throwable cause) {
            super("a reading for this sensor, type and recorded_at already exists", cause);
        }
    }

    /**
     * Throw when a value the store holds cannot be read as what it claims to be: a row that will not
     * map to its column type, a metric text the application cannot name. The stored data has to change
     * before the call can succeed, so no retry and no smaller answer will do.
     * <p>
     * Do not throw it for a metric name the store does not recognise: return the text the column holds
     * and leave the meaning to the application.
     */
    class CorruptDataException extends RuntimeException {

        public CorruptDataException(String detail) {
            super(detail);
        }

        public CorruptDataException(String detail, Throwable cause) {
            super(detail, cause);
        }
    }

    /**
     * Throw when the store could not do what it was asked for a reason no retry and no data change can
     * fix, and the cause is on this side: a statement the engine will not accept, a schema that does not
     * match the code, a constraint the code breaks. Say what failed; do not claim the stored data is at
     * fault, because the same exception covers a defect in a query.
     */
    class FailureException extends RuntimeException {

        public FailureException(String detail, Throwable cause) {
            super(detail, cause);
        }
    }

    /**
     * Throw when the store is momentarily unable to answer — no connection, a timeout, a lock, a
     * restart — and only then: the same call, unchanged, may succeed. Anything a retry cannot fix is a
     * {@link FailureException} or a {@link CorruptDataException}.
     */
    class TransientException extends RuntimeException {

        public TransientException(String detail, Throwable cause) {
            super(detail, cause);
        }
    }


    /**
     * Return the newest recorded_at in the store, or null when no readings are stored. It anchors a
     * query that names no range to the latest data, not to the wall clock.
     *
     * @throws TransientException when the store cannot be reached; the same call may succeed
     */
    Instant latestRecordedAt();


    /**
     * Return one aggregate per (sensor, type, statistic) that has data in [start, end). Apply the window
     * half-open: a reading exactly on a boundary belongs to the window that starts there, so it counts
     * once. Treat an empty sensor list as every sensor and an empty type list as every type. Omit a pair
     * with no data rather than returning it as zero.
     * <p>
     * Compute each requested statistic as {@link Aggregation} defines it.
     * <p>
     * Filter and return the metric as the text the store keeps in its column, not as a domain type: the
     * application owns the vocabulary and validates it before asking.
     *
     * @throws CorruptDataException when a stored value cannot be read as what it claims to be
     * @throws FailureException     when the store cannot answer for a reason no retry will fix
     * @throws TransientException   when the store cannot be reached; the same call may succeed
     */
    List<MetricAggregate> aggregate(Collection<Integer> sensor_ids, Collection<String> metrics,
                                    Instant start, Instant end, Collection<Aggregation> aggregations);

    /**
     * Return the readings in [start, end), oldest first, in a stable order within an instant. Apply the
     * window half-open, as {@link #aggregate} does. Treat an empty sensor list as every sensor and an
     * empty type list as every type. Return the metric as the text the store keeps in its column.
     *
     * @throws CorruptDataException when a stored value cannot be read as what it claims to be
     * @throws FailureException     when the store cannot answer for a reason no retry will fix
     * @throws TransientException   when the store cannot be reached; the same call may succeed
     */
    List<StoredMeasurement> find(Collection<Integer> sensor_ids, Collection<String> metrics,
                                 Instant start, Instant end);

    /**
     * Return the ids among {@code sensor_ids} that have at least one reading, in no particular order.
     * There is no sensor table to ask, so "exists" means exactly this: a sensor exists while readings
     * are held for it. An unknown id is not an error here — the caller decides what its absence means.
     *
     * @throws FailureException   when the store cannot answer for a reason no retry will fix
     * @throws TransientException when the store cannot be reached; the same call may succeed
     */
    List<Integer> sensorsWithReadings(Collection<Integer> sensor_ids);
}
