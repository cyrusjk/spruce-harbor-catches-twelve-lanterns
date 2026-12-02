package com.genesys.challenge.api;

import com.genesys.challenge.model.Measurement;
import com.genesys.challenge.store.Aggregation;
import com.genesys.challenge.store.MetricAggregate;
import com.genesys.challenge.store.Store;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import jakarta.servlet.http.HttpServletRequest;
import lombok.extern.slf4j.Slf4j;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * The measurements collection: {@code POST} records one reading; {@code GET} answers with the latest
 * value of each (sensor, metric) or, given a date range, with a statistic of it over that range.
 */
@Slf4j
@RestController
@RequestMapping("/measurements")
public class MeasurementController {

    /** Both bounds are whole days and both are included, so one day is the shortest window and 30 the longest. */
    private static final long LONGEST_DAYS = 30;

    /** The epoch as a date: no reading predates it, so no window may start before it. */
    private static final LocalDate EARLIEST_DAY = InputMeasurement.EARLIEST.atZone(ZoneOffset.UTC).toLocalDate();

    /** The query takes these and nothing else: an unknown parameter is refused, as an unknown body attribute is. */
    private static final List<String> QUERY_PARAMETERS =
            List.of("sensor", "type", "aggregation", "from", "to");

    /** One date cannot say which end of a window it is: a repeated bound is two windows, not one. */
    private static final List<String> SINGLE_VALUED_PARAMETERS = List.of("from", "to");

    private final Store store;
    private final Clock clock;

    public MeasurementController(Store store, Clock clock) {
        this.store = store;
        this.clock = clock;
    }

    /**
     * Records one measurement for a sensor id. recorded_at is the observation time and may lead the
     * server clock by at most a minute; the id is assigned by the store. An attribute this record does
     * not declare is rejected, not dropped.
     */
    @Operation(summary = "Record one measurement",
            description = "Records a single reading of one metric from one sensor. The body carries exactly "
                    + "one metric; there is no batch form. id is server-assigned and rejected in the body. "
                    + "The value is recorded to " + InputMeasurement.VALUE_DECIMALS
                    + " decimal places; a finer reading is refused rather than rounded. A reading that "
                    + "already exists for the same sensor, type and recorded_at is refused, because "
                    + "updates are not supported.")
    @ApiResponses({
            @ApiResponse(responseCode = "201", description = "Recorded; the body carries the new id"),
            @ApiResponse(responseCode = "400", description = "Invalid input: a missing field, a value "
                    + "of the wrong JSON type, an unknown type, an out-of-range value, a value finer than "
                    + InputMeasurement.VALUE_DECIMALS + " decimal places, a sensor id below zero, "
                    + "recorded_at more than a minute ahead of the "
                    + "server clock, or an attribute the request does not declare",
                    content = @Content(mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE, schema = @Schema(implementation = ProblemDetail.class))),
            @ApiResponse(responseCode = "409", description = "A reading for this sensor, type and "
                    + "recorded_at already exists; the detail names the sensor and the instant",
                    content = @Content(mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE, schema = @Schema(implementation = ProblemDetail.class))),
            @ApiResponse(responseCode = "415", description = "Request body is not application/json",
                    content = @Content(mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE, schema = @Schema(implementation = ProblemDetail.class))),
            @ApiResponse(responseCode = "503", description = "The store is momentarily unable to "
                    + "answer; the same request may succeed if retried",
                    content = @Content(mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE, schema = @Schema(implementation = ProblemDetail.class)))})
    @PostMapping
    public ResponseEntity<Map<String, Integer>> add(@RequestBody InputMeasurement measurement) {

        // the field rules and the type lookup live on the request record; see InputMeasurement.toStore
        Measurement toStore = measurement.toMeasurement(clock);

        int id;
        try {
            id = store.add(toStore);
        } catch (Store.AlreadyExistsException e) {
            log.warn("duplicate measurement rejected: {}", measurement);
            // the instant stored, which a truncated recording makes different from the one sent
            throw new ResponseStatusException(HttpStatus.CONFLICT, "a measurement of " + toStore.of().label
                    + " for sensor " + toStore.sensor_id() + " at " + toStore.recorded_at() + " already exists", e);
        }

        return ResponseEntity.status(HttpStatus.CREATED).body(Map.of("id", id));
    }

    /**
     * Two answers from one collection, chosen by the dates. With no range: the newest reading of every
     * (sensor, metric) the filters select — "the latest data" the brief asks for when no range is given,
     * one point per series rather than a day's history. With a range: one statistic per
     * (sensor, metric), average unless the caller names another.
     */
    @Operation(operationId = "measurements", summary = "The latest values, or a statistic over a date range",
            description = """
                    Two answers from one collection, chosen by the dates.
                    With no from/to: the latest value of every (sensor, metric) the filters select — the
                    newest reading of that series, whatever day it was taken on, with the instant it was
                    taken. 'aggregation' is refused here: a statistic over a single point has nothing to
                    compute.
                    With from and to: one row per (sensor, metric, statistic) over the range, of average
                    when 'aggregation' is omitted.
                    sensor: one or more ids, one 'sensor' per id. Omit it for every sensor.
                    type: the metrics to include, such as temperature and humidity. Omit for every metric.
                    aggregation: the statistic for the range, min, max, sum or average. Omit it for the
                    average; repeat it for several.
                    Dates, not times: from and to are whole days such as 2026-11-30, and both are included
                    in full, so to covers its day through 23:59:59.999. Days are UTC days: a reading at
                    2026-11-30T23:00:00+02:00 falls on 2026-11-30 in UTC only once that local day has passed.
                    A range is both dates or neither: one date alone leaves the other end undefined and is
                    refused.
                    Statistics are over readings, not over time: the reporting interval is unknown, so an
                    average is the mean of the stored values and a sum adds readings, not elapsed time. A
                    sum over a rate such as precipitation is arithmetically valid but is not an
                    accumulation over the range.""")
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "The latest value of each (sensor, metric), "
                    + "or one row per (sensor, metric, statistic) with data in the range",
                    content = @Content(mediaType = MediaType.APPLICATION_JSON_VALUE,
                            schema = @Schema(oneOf = {MeasurementsResponse.class, AggregateResponse.class}))),
            @ApiResponse(responseCode = "400", description = "A parameter this query does not take, a "
                    + "type that is not a metric name, a statistic that is not min, max, sum or average, "
                    + "'aggregation' sent without a date range, an empty value for 'sensor', 'type' or "
                    + "'aggregation', a date that is not a date or carries a time of day, only one of "
                    + "'from' and 'to', either sent more than once, 'to' before 'from', or a range outside "
                    + "1 to 30 days",
                    content = @Content(mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE, schema = @Schema(implementation = ProblemDetail.class))),
            @ApiResponse(responseCode = "404", description = "None of the requested sensors has any "
                    + "reading, so there is nothing to answer with",
                    content = @Content(mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE, schema = @Schema(implementation = ProblemDetail.class))),
            @ApiResponse(responseCode = "500", description = "A stored value this build cannot read, or a "
                    + "failure inside the store",
                    content = @Content(mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE, schema = @Schema(implementation = ProblemDetail.class))),
            @ApiResponse(responseCode = "503", description = "The store is momentarily unable to "
                    + "answer; the same request may succeed if retried",
                    content = @Content(mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE, schema = @Schema(implementation = ProblemDetail.class)))})
    @GetMapping
    public MeasurementQueryResult measurements(
            @Parameter(description = "One or more sensor ids, one 'sensor' per id such as "
                    + "'sensor=1&sensor=2'. Omit the parameter to include every sensor.")
            @RequestParam(name = "sensor", required = false) List<Integer> sensor,
            @Parameter(description = "The metrics to include, by name such as temperature and "
                    + "humidity; omit for every metric. Repeat for several. Values are in the metric's "
                    + "unit: " + Measurement.Of.UNITS + ".")
            @RequestParam(name = "type", required = false) List<String> metric,
            @Parameter(description = "The statistic for the range: min, max, sum or average. Omit it "
                    + "for the average; repeat for several. Needs a date range: without one it is refused.")
            @RequestParam(name = "aggregation", required = false) List<String> aggregation,
            @Parameter(description = "First UTC day of the range, included in full: a date such as "
                    + "2026-11-30, no time of day. Send it with 'to'; send neither, or both blank, for the "
                    + "latest values.")
            @RequestParam(name = "from", required = false)
            @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
            @Parameter(description = "Last UTC day of the range, included in full through 23:59:59.999: a "
                    + "date, not a time. Send it with 'from'; send neither, or both blank, for the latest "
                    + "values.")
            @RequestParam(name = "to", required = false)
            @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
            HttpServletRequest request) {

        // a list of ids has no single value to test, and no ids means all sensors, which the
        // requirement asks for; a blank metric or statistic is a mistake, not a request for everything
        requireNoBlankValues(request);
        requireKnownParameters(request);
        requireSingleValues(request);
        // a one-sided range has no answer to give: refuse it before the store is asked anything
        requireBothOrNeither(from, to);

        // a blank 'sensor' is refused above, so a list here holds ids and only ids
        List<Integer> sensors = null == sensor ? List.of() : sensor;
        List<Integer> negative = sensors.stream().filter(id -> id < 0).toList();
        if (!negative.isEmpty()) {
            // a sensor id is a number, not a reference, so a negative one is not wrong input to fix —
            // it is an id no reading can carry, and the answer treats it as one that does not exist
            log.warn("query names negative sensor ids, which no reading can carry: {}", negative);
        }
        // no registry exists to ask whether a sensor is real, so a sensor exists while the store holds
        // a reading for it: none of the named ones having one leaves nothing to answer with
        if (!sensors.isEmpty() && store.sensorsWithReadings(sensors).isEmpty()) {
            log.warn("rejected query: no readings exist for any of the sensors {}", sensors);
            throw new ResponseStatusException(HttpStatus.NOT_FOUND,
                    "no readings exist for any of the sensors " + sensors);
        }

        List<String> metrics = null == metric ? List.of()
                : metric.stream().map(MeasurementController::asOf).map(of -> of.label).toList();

        // no range: the newest reading of each series, and a statistic over one point has nothing to compute
        if (null == from) {
            requireNoStatisticWithoutRange(aggregation);
            return new MeasurementsResponse(store.latest(sensors, metrics).stream()
                    .map(row -> new MeasurementResult(row.sensor_id(), named(row.metric()),
                            row.value(), row.recorded_at()))
                    .toList());
        }

        Window window = window(from, to);
        // a range answers with a statistic; with none named, the average the requirement asks for
        List<Aggregation> requested = null == aggregation
                ? List.of(Aggregation.Average)
                : statisticsOf(aggregation);

        List<MetricAggregate> rows = store.aggregate(
                sensors, metrics, window.start(), window.end(), requested);

        return new AggregateResponse(window.from(), window.to(), rows.stream()
                .map(row -> new AggregateResult(row.sensor_id(), named(row.metric()),
                        row.aggregation().label, row.value()))
                .toList());
    }

    /**
     * A statistic says what to compute over a range. With no range the answer is one point per series,
     * so asking for one is a mistake rather than a silent no-op.
     */
    private static void requireNoStatisticWithoutRange(List<String> aggregation) {
        if (null == aggregation) {
            return;
        }
        log.warn("rejected query: 'aggregation' sent without a date range");
        throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                "'aggregation' needs a date range: send 'from' and 'to', or omit it for the latest values");
    }

    /**
     * The window a request named, or a 400 naming what is wrong with it. Days are UTC days: from starts
     * at 00:00:00.000 and to ends at the last millisecond of its own day, so both are covered in full.
     */
    static Window window(LocalDate from, LocalDate to) {

        // a date before the epoch converts to an instant that throws later, in the store's timestamp
        // conversion: a 400 here names the parameter instead of surfacing a 500 from the driver
        if (from.isBefore(EARLIEST_DAY) || to.isBefore(EARLIEST_DAY)) {
            log.warn("rejected date window {} to {}: before {}", from, to, EARLIEST_DAY);
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "the date window must start on or after " + EARLIEST_DAY);
        }
        if (to.isBefore(from)) {
            log.warn("rejected date window {} to {}: to is before from", from, to);
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "to must be on or after from");
        }
        long days = ChronoUnit.DAYS.between(from, to) + 1;
        // to before from is already refused, so days is at least one: only the upper bound can fail
        if (days > LONGEST_DAYS) {
            log.warn("rejected date window {} to {}: {} days, allowed 1 to 30", from, to, days);
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "the date window must span between 1 and 30 days, but covered " + days);
        }
        return new Window(from, to);
    }

    /**
     * The brief defines a window by both dates or by neither. One date alone has no defined other
     * end, so there is no answer to give and nothing to infer from the missing one.
     */
    static void requireBothOrNeither(LocalDate from, LocalDate to) {
        if ((null == from && null == to) || (null != from && null != to)) {
            return;
        }
        String sent = null != from ? "from" : "to";
        String missing = null != from ? "to" : "from";
        String end = null != from ? "end" : "start";
        log.warn("rejected date window: '{}' sent without '{}'", sent, missing);
        throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                "'" + sent + "' was sent without '" + missing + "': the window has no defined " + end
                        + ". Send both dates, or neither for the latest values.");
    }

    /**
     * A blank value is a client mistake, not a request for everything, so each parameter says what
     * omitting it would have meant. {@code sensor} is included because omitting the parameter is what
     * means "every sensor": the parameter with no value asks for neither a filter nor all of them.
     */
    private static void requireNoBlankValues(HttpServletRequest request) {
        requireNotBlank(request, "sensor", "omit it to include every sensor");
        requireNotBlank(request, "type", "omit it to mean every metric");
        requireNotBlank(request, "aggregation", "omit it to mean the average over the range");
    }

    private static void requireNotBlank(HttpServletRequest request, String name, String ifOmitted) {
        String[] values = request.getParameterValues(name);
        if (null == values) {
            return;
        }
        // the container never yields a null element, only empty strings
        for (String value : values) {
            if (value.isBlank()) {
                log.warn("rejected query parameter '{}': sent with no value", name);
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                        "'" + name + "' has no value; " + ifOmitted);
            }
        }
    }

    /** An unknown parameter is refused rather than ignored, matching how the body treats an unknown attribute. */
    private static void requireKnownParameters(HttpServletRequest request) {
        for (String name : request.getParameterMap().keySet()) {
            if (!QUERY_PARAMETERS.contains(name)) {
                log.warn("rejected unknown query parameter '{}'", name);
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                        "'" + name + "' is not a parameter of this query; it takes "
                                + String.join(", ", QUERY_PARAMETERS));
            }
        }
    }

    /**
     * A bound sent twice is two different windows and no way to choose between them. Spring binds the
     * first value of a repeated name and drops the rest, so without this check the second value would
     * be silently ignored and the answer would describe a window the caller did not unambiguously ask
     * for. The repeatable parameters are the other three; these two are one date each.
     */
    private static void requireSingleValues(HttpServletRequest request) {
        for (String name : SINGLE_VALUED_PARAMETERS) {
            String[] values = request.getParameterValues(name);
            if (null != values && values.length > 1) {
                log.warn("rejected query parameter '{}': sent {} times", name, values.length);
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                        "'" + name + "' was sent " + values.length + " times; the window takes one '"
                                + name + "' date");
            }
        }
    }

    /** The published label a stored metric names; a text this build cannot name is broken data. */
    private static String named(String metric) {
        Optional<Measurement.Of> of = Measurement.Of.byLabel(metric);
        if (of.isEmpty()) {
            log.error("rejected a query over an unknown stored metric: '{}'", metric);
            throw new Store.CorruptDataException("the store holds a metric this build cannot name: " + metric);
        }
        return of.get().label;
    }

    /** Only called with a non-blank label: the body and the query parameters are checked first. */
    private static Measurement.Of asOf(String label) {
        Optional<Measurement.Of> of = Measurement.Of.byLabel(label);
        if (of.isEmpty()) {
            log.warn("rejected unknown metric '{}': one of {}", label, Measurement.Of.LABELS);
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "'type' must be one of " + Measurement.Of.LABELS + ", not '" + label + "'");
        }
        return of.get();
    }

    /** Matched on the published label, not the enum constant name, so the wire name can differ from the code. */
    private static Aggregation statistic(String name) {
        Optional<Aggregation> aggregation = Aggregation.byLabel(name);
        if (aggregation.isEmpty()) {
            log.warn("rejected unknown statistic '{}': one of {}", name, Aggregation.LABELS);
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "unknown aggregation: " + name);
        }
        return aggregation.get();
    }

    private static List<Aggregation> statisticsOf(List<String> names) {
        return names.stream().map(MeasurementController::statistic).distinct().toList();
    }

    /**
     * The days a request asked for, resolved to the instants the store is queried with. Both ends are
     * whole days, so {@code to} runs to the last millisecond of its own day: the end is exclusive of
     * the following midnight, which includes 23:59:59.999.
     */
    record Window(LocalDate from, LocalDate to) {

        Instant start() {
            return from.atStartOfDay(ZoneOffset.UTC).toInstant();
        }

        Instant end() {
            return to.plusDays(1).atStartOfDay(ZoneOffset.UTC).toInstant();
        }
    }
}
