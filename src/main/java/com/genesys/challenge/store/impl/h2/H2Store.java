package com.genesys.challenge.store.impl.h2;

import com.genesys.challenge.model.Measurement;
import com.genesys.challenge.store.Aggregation;
import com.genesys.challenge.store.MetricAggregate;
import com.genesys.challenge.store.Store;
import com.genesys.challenge.store.StoredMeasurement;
import com.genesys.challenge.store.StoreProperties;
import jakarta.annotation.PostConstruct;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.core.io.ResourceLoader;
import org.springframework.dao.DataAccessException;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.dao.IncorrectResultSizeDataAccessException;
import org.springframework.dao.TransientDataAccessException;
import org.springframework.dao.TypeMismatchDataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.init.ScriptUtils;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.stereotype.Component;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Objects;

@Slf4j
@Component
@ConditionalOnProperty(name = "store.type", havingValue = "h2")
public class H2Store implements Store {

    private static final String INSERT =
            "INSERT INTO measurement (recorded_at, sensor_id, measurement_value, of) VALUES (?, ?, ?, ?)";

    private final JdbcTemplate jdbc;
    private final StoreProperties props;
    private final ResourceLoader resources;

    public H2Store(JdbcTemplate jdbc, StoreProperties props, ResourceLoader resources) {
        this.jdbc = jdbc;
        this.props = props;
        this.resources = resources;
    }

    /**
     * Runs the schema and, for purposes of this exercise, the fixture. Separate from the constructor so a
     * test can build the store without a script, and Spring still runs it before the bean is used.
     */
    @PostConstruct
    void initialise() {
        if (props.initDb()) {
            run(props.initFile(), "store.init_db", "store.init_file");
            log.info("H2 schema created from {}", props.initFile());
        }
        if (props.loadTestData()) {
            run(props.testDataFile(), "store.load_test_data", "store.test_data_file");
            log.info("H2 test data loaded from {}", props.testDataFile());
        }
    }

    @Override
    public int add(Measurement measurement) {

        // no pre-check: it costs a second round trip on every insert and cannot remove this catch,
        // since two concurrent requests can both pass it
        KeyHolder key = new GeneratedKeyHolder();
        try {
            jdbc.update(connection -> {
                PreparedStatement ps = connection.prepareStatement(INSERT, new String[]{"id"});
                // bound exactly as the model carries it: the request record floors the fraction to
                // the millisecond before this point, so the column is never asked to round a value
                ps.setObject(1, utc(measurement.recorded_at()));
                ps.setInt(2, measurement.sensor_id());
                ps.setBigDecimal(3, measurement.value());
                // the metric's published label; the store never interprets it
                ps.setString(4, measurement.of().label);
                return ps;
            }, key);
        } catch (DuplicateKeyException e) {
            // The constraint is the duplicate check, and translating here keeps every JDBC type inside
            // the store. Not logged: the caller knows the request that caused it (this class holds a
            // model, the caller holds what the client sent), so it would be the same event twice.
            throw new AlreadyExistsException(e);
        } catch (DataAccessException e) {
            throw storeFailure(e, "recording " + measurement);
        }

        return key.getKey().intValue();
    }

    @Override
    public Instant latestRecordedAt() {
        try {
            List<Instant> newest = jdbc.query("SELECT MAX(recorded_at) FROM measurement", (rs, i) -> {
                OffsetDateTime at = rs.getObject(1, OffsetDateTime.class);
                return null == at ? null : at.toInstant();
            });
            return newest.isEmpty() ? null : newest.get(0);
        } catch (DataAccessException e) {
            throw storeFailure(e, "the latest recorded_at query");
        }
    }

    @Override
    public List<MetricAggregate> aggregate(Collection<Integer> sensor_ids, Collection<String> metrics,
                                           Instant start, Instant end, Collection<Aggregation> aggregations) {

        // One statement per statistic, at most four.
        List<MetricAggregate> rows = new ArrayList<>();
        for (Aggregation aggregation : aggregations) {
            rows.addAll(aggregate(sensor_ids, metrics, start, end, aggregation));
        }
        return rows;
    }

    private List<MetricAggregate> aggregate(Collection<Integer> sensor_ids, Collection<String> metrics,
                                            Instant start, Instant end, Aggregation aggregation) {

        // The aggregate function cannot be a bind parameter, so it is picked from the enum and never from input.
        String function = switch (aggregation) {
            case Minimum -> "MIN";
            case Maximum -> "MAX";
            case Sum -> "SUM";
            case Average -> "AVG";
        };

        // half-open [start, end): BETWEEN would include a reading on the boundary in both adjacent windows
        StringBuilder sql = new StringBuilder("SELECT sensor_id, of, ").append(function)
                .append("(measurement_value) AS agg_value FROM measurement");
        List<Object> args = new ArrayList<>();
        window(sql, args, start, end);
        appendFilters(sql, args, sensor_ids, metrics);

        sql.append(" GROUP BY sensor_id, of ORDER BY sensor_id, of");

        try {
            return jdbc.query(sql.toString(),
                    (rs, i) -> new MetricAggregate(rs.getInt("sensor_id"), rs.getString("of"),
                            aggregation, rs.getBigDecimal("agg_value")),
                    args.toArray());
        } catch (DataAccessException e) {
            throw storeFailure(e, "aggregate " + aggregation + " over " + start + " to " + end);
        }
    }

    @Override
    public List<StoredMeasurement> find(Collection<Integer> sensor_ids, Collection<String> metrics,
                                        Instant start, Instant end) {

        // the same half-open window and filters as aggregate(): a reading on a boundary belongs to the
        // window that starts there
        StringBuilder sql = new StringBuilder(
                "SELECT recorded_at, sensor_id, measurement_value, of FROM measurement");
        List<Object> args = new ArrayList<>();
        window(sql, args, start, end);
        appendFilters(sql, args, sensor_ids, metrics);
        sql.append(" ORDER BY recorded_at, sensor_id, of");

        try {
            return jdbc.query(sql.toString(),
                    (rs, i) -> new StoredMeasurement(
                            rs.getObject("recorded_at", OffsetDateTime.class).toInstant(),
                            rs.getInt("sensor_id"), rs.getBigDecimal("measurement_value"), rs.getString("of")),
                    args.toArray());
        } catch (DataAccessException e) {
            throw storeFailure(e, "readings over " + start + " to " + end);
        }
    }

    @Override
    public List<Integer> sensorsWithReadings(Collection<Integer> sensor_ids) {

        // no registry exists, so a sensor exists exactly while readings are held for it
        StringBuilder sql = new StringBuilder("SELECT DISTINCT sensor_id FROM measurement WHERE sensor_id IN (")
                .append("?,".repeat(sensor_ids.size() - 1)).append("?)");

        try {
            return jdbc.queryForList(sql.toString(), Integer.class, sensor_ids.toArray());
        } catch (DataAccessException e) {
            throw storeFailure(e, "sensor existence for " + sensor_ids);
        }
    }

    /** The half-open window both reads share: a reading on a boundary belongs to the window that starts there. */
    private static void window(StringBuilder sql, List<Object> args, Instant start, Instant end) {
        sql.append(" WHERE recorded_at >= ? AND recorded_at < ?");
        args.add(utc(start));
        args.add(utc(end));
    }

    /** An empty list is "every one", which the store expresses as no predicate at all. */
    private static void appendFilters(StringBuilder sql, List<Object> args,
                                      Collection<Integer> sensor_ids, Collection<String> metrics) {
        if (!sensor_ids.isEmpty()) {
            sql.append(" AND sensor_id IN (").append("?,".repeat(sensor_ids.size() - 1)).append("?)");
            args.addAll(sensor_ids);
        }
        if (!metrics.isEmpty()) {
            sql.append(" AND of IN (").append("?,".repeat(metrics.size() - 1)).append("?)");
            args.addAll(metrics);
        }
    }

    /**
     * {@link Store} declares three failures and no JDBC type may leave this class, so every driver error
     * is classified here. A lost connection, a timeout or a lock may clear on its own and the same call a
     * moment later can succeed ({@link TransientException}). A value that will not map back to its column
     * is the stored data's fault ({@link CorruptDataException}). Everything else — a statement the engine
     * rejects, a schema that does not match the code — is a defect on this side, and calling it corrupt
     * data would send an operator looking at the rows instead of at the build ({@link FailureException}).
     *
     * @param operation what was being attempted, in the words a reader of the log needs
     */
    static RuntimeException storeFailure(DataAccessException e, String operation) {
        String cause = e.getMostSpecificCause().getMessage();
        if (e instanceof TransientDataAccessException || e instanceof DataAccessResourceFailureException) {
            log.warn("{} failed and may be retried: {}", operation, cause);
            return new TransientException("the store could not be reached", e);
        }
        if (e instanceof TypeMismatchDataAccessException || e instanceof IncorrectResultSizeDataAccessException) {
            log.error("{} failed: a stored value cannot be read: {}", operation, cause);
            return new CorruptDataException("a stored value cannot be read as its column type: " + cause, e);
        }
        log.error("{} failed: {}", operation, cause);
        return new FailureException(operation + " failed", e);
    }

    private static OffsetDateTime utc(Instant instant) {
        return OffsetDateTime.ofInstant(instant, ZoneOffset.UTC);
    }

    private void run(String location, String flag, String fileProperty) {

        if (null == location || location.isBlank()) {
            log.error("{} is true but {} is not set: no database script to run", flag, fileProperty);
            throw new IllegalStateException(flag + " is true but " + fileProperty + " is not set");
        }
        try (Connection connection = Objects.requireNonNull(jdbc.getDataSource()).getConnection()) {
            ScriptUtils.executeSqlScript(connection, resources.getResource(location));
        } catch (Exception e) {
            log.error("cannot run {}: {}", location, e.getMessage(), e);
            throw new IllegalStateException("cannot run " + location, e);
        }
    }
}
