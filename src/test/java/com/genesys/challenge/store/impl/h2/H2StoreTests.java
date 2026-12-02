package com.genesys.challenge.store.impl.h2;

import com.genesys.challenge.api.InputMeasurement;
import com.genesys.challenge.model.Measurement;
import com.genesys.challenge.store.MetricAggregate;
import com.genesys.challenge.store.Store;
import com.genesys.challenge.store.StoredMeasurement;
import com.genesys.challenge.store.Aggregation;
import com.genesys.challenge.store.StoreProperties;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.DefaultResourceLoader;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;

import static com.genesys.challenge.model.Measurement.Of.Humidity;
import static com.genesys.challenge.model.Measurement.Of.Temperature;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The store on its own H2 database, so the empty-table and duplicate paths are reachable without
 * disturbing the shared context. No Spring context: the point is the SQL and the guards around it.
 */
class H2StoreTests {

    private static final String SCHEMA = "classpath:store/impl/h2/schema.sql";
    private static final String FIXTURE = "classpath:store/impl/h2/test_data.sql";
    private static final Instant AT = Instant.parse("2026-11-30T10:00:00Z");

    @Test
    void reportsNoLatestValuesForAnEmptyStore() {
        assertTrue(store(props(true, SCHEMA, false, null)).latest(List.of(), List.of()).isEmpty());
    }

    @Test
    void returnsTheNewestReadingOfEachSeriesNotTheInsertionOrder() {
        H2Store store = store(props(true, SCHEMA, false, null));
        // three readings of one series, inserted out of chronological order: one row comes back, the newest
        store.add(reading(AT, 1, "1"));
        store.add(reading(AT.minusSeconds(60), 1, "2"));
        store.add(reading(AT.plusSeconds(60), 1, "3"));
        // a second series is a second row, at its own newest instant
        store.add(new Measurement(AT.minusSeconds(300), 1, BigDecimal.valueOf(80), Humidity));

        List<StoredMeasurement> rows = store.latest(List.of(), List.of());

        assertEquals(List.of("80", "3"),
                rows.stream().map(row -> row.value().stripTrailingZeros().toPlainString()).toList(),
                rows.toString());
        assertEquals(List.of("humidity", "temperature"), rows.stream().map(StoredMeasurement::metric).toList());
        assertEquals(AT.plusSeconds(60), rows.get(1).recorded_at());
    }

    @Test
    void assignsIncreasingIdsAndRefusesARepeatedReading() {
        H2Store store = store(props(true, SCHEMA, false, null));
        int first = store.add(reading(AT, 1, "10.5"));
        int second = store.add(reading(AT.plusSeconds(60), 1, "10.6"));
        assertTrue(second > first, first + " then " + second);
        assertThrows(Store.AlreadyExistsException.class, () -> store.add(reading(AT, 1, "10.5")));
        // the same instant for a different metric is a different reading
        assertTrue(store.add(new Measurement(AT, 1, BigDecimal.ONE, Humidity)) > second);
    }

    @Test
    void aggregatesEverySensorAndTypeWhenNoFilterIsGiven() {
        H2Store store = seeded();
        List<MetricAggregate> rows = store.aggregate(List.of(), List.of(), AT.minusSeconds(3600),
                AT.plusSeconds(3600), List.of(Aggregation.Average));
        assertEquals(3, rows.size(), rows.toString());
        assertEquals(List.of("humidity", "temperature", "temperature"),
                rows.stream().map(MetricAggregate::metric).toList());
    }

    @Test
    void filtersBySensorAndType() {
        H2Store store = seeded();
        List<MetricAggregate> bySensor = store.aggregate(List.of(2), List.of(), AT.minusSeconds(3600),
                AT.plusSeconds(3600), List.of(Aggregation.Average));
        assertEquals(1, bySensor.size());
        assertValue("9.9", bySensor.get(0).value());

        List<MetricAggregate> byType = store.aggregate(List.of(), List.of("temperature"), AT.minusSeconds(3600),
                AT.plusSeconds(3600), List.of(Aggregation.Average));
        assertEquals(2, byType.size());

        List<MetricAggregate> both = store.aggregate(List.of(1), List.of("humidity"), AT.minusSeconds(3600),
                AT.plusSeconds(3600), List.of(Aggregation.Average));
        assertEquals(1, both.size());
        assertValue("80", both.get(0).value());
    }

    @Test
    void returnsOneRowPerStatisticAsked() {
        H2Store store = seeded();
        List<MetricAggregate> rows = store.aggregate(List.of(1), List.of("temperature"), AT.minusSeconds(3600),
                AT.plusSeconds(3600),
                List.of(Aggregation.Minimum, Aggregation.Maximum, Aggregation.Sum, Aggregation.Average));
        assertEquals(4, rows.size(), rows.toString());
        assertValue("10.8", valueOf(rows, Aggregation.Minimum));
        assertValue("12.1", valueOf(rows, Aggregation.Maximum));
        assertValue("34.1", valueOf(rows, Aggregation.Sum));
        // a quotient carries as many digits as the column scale allows, so pin the value, not its text
        assertEquals(34.1 / 3, valueOf(rows, Aggregation.Average).doubleValue(), 1e-12);
    }

    @Test
    void writesTheInstantItWasGivenWithoutReshapingIt() {
        // the store neither rounds nor rescales: whatever the model carries is what the row holds, so
        // shaping has one owner (the request record) and a swapped store cannot silently differ
        JdbcTemplate jdbc = jdbc();
        H2Store store = store(jdbc, props(true, SCHEMA, false, null));
        Instant asGiven = Instant.parse("2026-11-30T10:00:00.123456Z");
        store.add(reading(asGiven, 1, "1"));

        assertEquals(asGiven, jdbc.queryForObject("SELECT recorded_at FROM measurement",
                OffsetDateTime.class).toInstant());
    }

    @Test
    void hasNoRowsOutsideTheWindowAndTreatsTheEndAsExclusive() {
        H2Store store = seeded();
        assertTrue(store.aggregate(List.of(), List.of(), AT.plusSeconds(7200), AT.plusSeconds(10_800),
                List.of(Aggregation.Average)).isEmpty());
        // the only reading at AT is in [AT, AT+1s) and not in [AT-1s, AT)
        assertEquals(1, store.aggregate(List.of(2), List.of(), AT, AT.plusSeconds(1),
                List.of(Aggregation.Sum)).size());
        assertTrue(store.aggregate(List.of(2), List.of(), AT.minusSeconds(1), AT,
                List.of(Aggregation.Sum)).isEmpty());
    }

    @Test
    void keepsSixDecimalsExactlyAsSent() {
        // the column is DECIMAL(12, 6) and the API accepts at most six places: this is the assertion
        // that the two numbers agree, since nothing else couples the DDL to the controller's constant
        H2Store store = store(props(true, SCHEMA, false, null));
        store.add(new Measurement(AT, 1, new BigDecimal("1.234567"), Temperature));
        List<MetricAggregate> rows = store.aggregate(List.of(1), List.of("temperature"), AT.minusSeconds(1),
                AT.plusSeconds(1), List.of(Aggregation.Minimum));
        assertValue("1.234567", rows.get(0).value());
    }

    @Test
    void keepsCoordinateGradePrecision() {
        // a reading the API accepts at its full scale must survive the round trip unchanged
        H2Store store = store(props(true, SCHEMA, false, null));
        store.add(new Measurement(AT, 1, new BigDecimal("100.000001"), Temperature));
        List<MetricAggregate> rows = store.aggregate(List.of(1), List.of("temperature"), AT.minusSeconds(1),
                AT.plusSeconds(1), List.of(Aggregation.Maximum));
        assertValue("100.000001", rows.get(0).value());
    }

    @Test
    void returnsOneLatestRowPerSensorAndMetric() {
        H2Store store = seeded();

        List<StoredMeasurement> rows = store.latest(List.of(), List.of());

        // sensor 1 temperature has three readings and sensor 1 humidity one: three series, three rows
        assertEquals(List.of("80", "12.1", "9.9"),
                rows.stream().map(row -> row.value().stripTrailingZeros().toPlainString()).toList(),
                rows.toString());
        assertTrue(rows.stream().anyMatch(row -> row.sensor_id() == 1
                && "temperature".equals(row.metric())), rows.toString());
        assertEquals(AT.plusSeconds(600), rows.stream()
                .filter(row -> row.sensor_id() == 1 && "temperature".equals(row.metric()))
                .findFirst().orElseThrow().recorded_at());
    }

    @Test
    void filtersLatestBySensorAndMetric() {
        H2Store store = seeded();

        assertEquals(1, store.latest(List.of(2), List.of()).size());
        assertEquals(2, store.latest(List.of(), List.of("temperature")).size());
        assertEquals(1, store.latest(List.of(1), List.of("humidity")).size());
        assertTrue(store.latest(List.of(999), List.of()).isEmpty());
    }

    @Test
    void returnsTheStoredMetricTextForLatestWithoutNamingIt() {
        JdbcTemplate jdbc = jdbc();
        H2Store store = store(jdbc, props(true, SCHEMA, false, null));
        jdbc.update("INSERT INTO measurement (recorded_at, sensor_id, measurement_value, of) "
                + "VALUES (?, 1, 5.0, 'Smog')", OffsetDateTime.ofInstant(AT, ZoneOffset.UTC));

        List<StoredMeasurement> rows = store.latest(List.of(), List.of());

        assertEquals(List.of("Smog"), rows.stream().map(StoredMeasurement::metric).toList());
    }

    @Test
    void reportsWhichOfTheNamedSensorsHaveReadings() {
        H2Store store = seeded();

        // no registry exists: a sensor exists while readings are held for it
        assertEquals(List.of(1, 2), store.sensorsWithReadings(List.of(1, 9, 2, -1)).stream().sorted().toList());
        assertTrue(store.sensorsWithReadings(List.of(999)).isEmpty());
    }

    @Test
    void reportsAFailedSensorLookupAsAPermanentStoreFailure() {
        JdbcTemplate jdbc = jdbc();
        H2Store store = store(jdbc, props(true, SCHEMA, false, null));
        jdbc.execute("DROP TABLE measurement");

        Store.FailureException broken = assertThrows(Store.FailureException.class,
                () -> store.sensorsWithReadings(List.of(1)));
        assertTrue(broken.getMessage().startsWith("sensor existence for "), broken.getMessage());
    }

    @Test
    void reportsAFailedReadAsAPermanentStoreFailure() {
        JdbcTemplate jdbc = jdbc();
        H2Store store = store(jdbc, props(true, SCHEMA, false, null));
        jdbc.execute("DROP TABLE measurement");

        Store.FailureException broken = assertThrows(Store.FailureException.class,
                () -> store.latest(List.of(), List.of()));
        assertEquals("the latest reading of each series failed", broken.getMessage());
    }

    @Test
    void refusesToInitWithoutNamingTheScript() {
        IllegalStateException init = assertThrows(IllegalStateException.class,
                () -> store(props(true, null, false, null)));
        assertEquals("store.init_db is true but store.init_file is not set", init.getMessage());

        IllegalStateException seed = assertThrows(IllegalStateException.class,
                () -> store(props(false, null, true, " ")));
        assertEquals("store.load_test_data is true but store.test_data_file is not set", seed.getMessage());
    }

    @Test
    void failsLoudlyWhenTheScriptIsMissing() {
        IllegalStateException missing = assertThrows(IllegalStateException.class,
                () -> store(props(true, "classpath:store/impl/h2/nope.sql", false, null)));
        assertTrue(missing.getMessage().startsWith("cannot run classpath:store/impl/h2/nope.sql"), missing.getMessage());
    }

    @Test
    void reportsAnUnreachableStoreAsRetryable() {
        // nothing listens on that port: the same call a moment later could succeed
        DriverManagerDataSource dead = new DriverManagerDataSource("jdbc:h2:tcp://127.0.0.1:1/mem:nowhere", "sa", "");
        H2Store store = new H2Store(new JdbcTemplate(dead), props(false, null, false, null),
                new DefaultResourceLoader());

        Store.TransientException outage = assertThrows(Store.TransientException.class,
                () -> store.latest(List.of(), List.of()));
        assertTrue(outage.getMessage().contains("could not be reached"), outage.getMessage());
    }

    @Test
    void reportsAFailedAggregateAsAPermanentStoreFailure() {
        JdbcTemplate jdbc = jdbc();
        H2Store store = store(jdbc, props(true, SCHEMA, false, null));
        jdbc.execute("DROP TABLE measurement");

        Store.FailureException broken = assertThrows(Store.FailureException.class,
                () -> store.aggregate(List.of(1), List.of("temperature"), AT, AT.plusSeconds(60),
                        List.of(Aggregation.Average)));
        assertTrue(broken.getMessage().startsWith("aggregate Average over"), broken.getMessage());
    }

    @Test
    void classifiesADriverFailureByWhatItMeans() {
        // no JDBC type escapes the store, so the three outcomes are decided here
        assertTrue(H2Store.storeFailure(new org.springframework.dao.DataAccessResourceFailureException(
                "connect refused"), "op") instanceof Store.TransientException);

        // a value that will not map back to its column is the data's fault
        assertTrue(H2Store.storeFailure(new org.springframework.dao.TypeMismatchDataAccessException(
                "cannot convert"), "op") instanceof Store.CorruptDataException);

        // a statement the engine rejects is this side's fault, and must not be called corrupt data
        assertTrue(H2Store.storeFailure(new org.springframework.jdbc.BadSqlGrammarException(
                "bad sql", "SELECT nope", new java.sql.SQLException("bad")) , "op")
                instanceof Store.FailureException);
    }

    @Test
    void refusesToWriteToABrokenSchemaAsAPermanentStoreFailure() {
        JdbcTemplate jdbc = jdbc();
        H2Store store = store(jdbc, props(true, SCHEMA, false, null));
        jdbc.execute("DROP TABLE measurement");

        Store.FailureException broken = assertThrows(Store.FailureException.class,
                () -> store.add(reading(AT, 1, "1")));
        assertTrue(broken.getMessage().endsWith(" failed"), broken.getMessage());
    }

    @Test
    void returnsTheStoredMetricTextWithoutNamingIt() {
        // another writer, or an enum constant renamed after the row was stored. The store reports the
        // text it holds and nothing else: naming a metric is the application's job, and refusing to
        // answer is its decision too (asserted against the API in AggregationApiTests)
        JdbcTemplate jdbc = jdbc();
        H2Store store = store(jdbc, props(true, SCHEMA, false, null));
        jdbc.update("INSERT INTO measurement (recorded_at, sensor_id, measurement_value, of) "
                + "VALUES (?, 1, 5.0, 'Smog')", OffsetDateTime.ofInstant(AT, ZoneOffset.UTC));

        List<MetricAggregate> rows = store.aggregate(List.of(), List.of(), AT.minusSeconds(1),
                AT.plusSeconds(1), List.of(Aggregation.Sum));

        assertEquals(List.of("Smog"), rows.stream().map(MetricAggregate::metric).toList());
    }

    @Test
    void theColumnScaleIsWhatTheApiAccepts() {
        // the DDL and InputMeasurement.VALUE_DECIMALS are one promise; this is the assertion that
        // holds them together, so neither can drift without a failure
        JdbcTemplate jdbc = jdbc();
        store(jdbc, props(true, SCHEMA, false, null));

        Integer scale = jdbc.queryForObject("SELECT NUMERIC_SCALE FROM INFORMATION_SCHEMA.COLUMNS "
                + "WHERE TABLE_NAME = 'MEASUREMENT' AND COLUMN_NAME = 'MEASUREMENT_VALUE'", Integer.class);

        assertEquals(InputMeasurement.VALUE_DECIMALS, scale);
    }

    /** Two readings at AT for sensor 1 plus one for sensor 2, so every filter has something to exclude. */
    private static H2Store seeded() {
        H2Store store = store(props(true, SCHEMA, false, null));
        store.add(reading(AT, 1, "11.2"));
        store.add(new Measurement(AT, 1, BigDecimal.valueOf(80), Humidity));
        store.add(reading(AT.minusSeconds(600), 1, "10.8"));
        store.add(reading(AT.plusSeconds(600), 1, "12.1"));
        store.add(reading(AT, 2, "9.9"));
        return store;
    }

    /** H2 pads a DECIMAL to the column scale, so compare by value, never by scale. */
    private static void assertValue(String expected, BigDecimal actual) {
        assertEquals(0, new BigDecimal(expected).compareTo(actual), expected + " but was " + actual);
    }

    private static BigDecimal valueOf(List<MetricAggregate> rows, Aggregation aggregation) {
        return rows.stream().filter(row -> row.aggregation() == aggregation).findFirst()
                .orElseThrow().value();
    }

    private static Measurement reading(Instant at, int sensor, String value) {
        return new Measurement(at, sensor, new BigDecimal(value), Temperature);
    }

    private static StoreProperties props(boolean initDb, String initFile, boolean loadTestData, String testDataFile) {
        return new StoreProperties("h2", initDb, initFile, loadTestData, testDataFile);
    }

    /** DB_CLOSE_DELAY keeps the in-memory database alive between the connections this creates. */
    private static JdbcTemplate jdbc() {
        return new JdbcTemplate(new DriverManagerDataSource(
                "jdbc:h2:mem:store-" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1", "sa", ""));
    }

    private static H2Store store(StoreProperties props) {
        return store(jdbc(), props);
    }

    /** Spring runs {@code initialise} after construction; a hand-built store has to ask for it. */
    private static H2Store store(JdbcTemplate jdbc, StoreProperties props) {
        H2Store store = new H2Store(jdbc, props, new DefaultResourceLoader());
        store.initialise();
        return store;
    }
}
