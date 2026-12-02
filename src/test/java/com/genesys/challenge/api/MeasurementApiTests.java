package com.genesys.challenge.api;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import org.springframework.http.MediaType;

import static org.springframework.http.MediaType.APPLICATION_JSON;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/**
 * The HTTP plumbing: that a body reaches the controller, that a rejection becomes a ProblemDetail,
 * that a duplicate becomes a 409. The field rules themselves are unit tested in
 * {@link InputMeasurementTests} and the window in {@link MeasurementControllerTests}, so a web
 * context is only paid for here where the web layer is the thing under test.
 */
@SpringBootTest
@AutoConfigureMockMvc
class MeasurementApiTests {

    private static final String SENSOR_EXPECTATION =
            "sensor: expects a whole number written as a JSON integer, such as 8";

    private static final Instant NOW = Instant.now().truncatedTo(ChronoUnit.SECONDS);

    @Autowired
    private JdbcTemplate jdbc;

    private static final ObjectMapper JSON = new ObjectMapper();

    @Autowired
    private MockMvc mockMvc;

    @Test
    void recordsAReading() throws Exception {
        JsonNode body = perform(reading(101, "temperature", "12.5", NOW.minusSeconds(60)), 201);
        assertTrue(body.get("id").asInt() > 0, "id");
    }

    @Test
    void rejectsAMissingSensor() throws Exception {
        JsonNode problem = perform(json("""
                {"type":"temperature","value":1.2,"recorded_at":"%s"}""".formatted(NOW.minusSeconds(300))), 400);
        assertEquals("sensor", problem.get("field").asString());
        assertEquals("sensor: expects a whole number written as a JSON integer, such as 8", problem.get("detail").asString());
    }

    @Test
    void namesTheFieldOfADateThatIsNotAnInstant() throws Exception {
        JsonNode problem = perform(json("""
                {"sensor":120,"type":"temperature","value":1.2,"recorded_at":"yesterday"}"""), 400);
        assertEquals("recorded_at", problem.get("field").asString());
        assertEquals("recorded_at: 'yesterday' is not an instant; use ISO-8601 with an offset, "
                + "such as 2026-11-30T10:00:00Z", problem.get("detail").asString());
        assertContract(problem, "invalid-value", false);
    }

    @Test
    void namesTheFieldOfAValueThatIsNotANumber() throws Exception {
        JsonNode problem = perform(json("""
                {"sensor":121,"type":"temperature","value":"warm","recorded_at":"%s"}"""
                .formatted(NOW.minusSeconds(60))), 400);
        assertEquals("value", problem.get("field").asString());
        assertEquals("value: expects a number written as a JSON number, such as 12.5", problem.get("detail").asString());
    }

    @Test
    void namesTheFieldOfAValueThatIsNotAnInteger() throws Exception {
        JsonNode problem = perform(json("""
                {"sensor":"many","type":"temperature","value":1.2,"recorded_at":"%s"}"""
                .formatted(NOW.minusSeconds(60))), 400);
        assertEquals("sensor", problem.get("field").asString());
        assertEquals("sensor: expects a whole number written as a JSON integer, such as 8", problem.get("detail").asString());
    }

    @Test
    void rejectsADateBeforeTheEpoch() throws Exception {
        // a legal Instant that no observation predates, and that no timestamp column can hold: it used
        // to reach the store and surface as a 500 with no detail at all
        JsonNode problem = perform(reading(122, "temperature", "1.2",
                Instant.parse("-1000000000-01-01T00:00:00Z")), 400);
        assertEquals("recorded_at must not be before " + InputMeasurement.EARLIEST,
                problem.get("detail").asString());
        // one second before the epoch is refused, the epoch itself is accepted
        assertEquals("recorded_at must not be before 1970-01-01T00:00:00Z",
                perform(reading(122, "temperature", "1.2", Instant.EPOCH.minusSeconds(1)), 400)
                        .get("detail").asString());
        perform(reading(122, "temperature", "1.2", Instant.EPOCH), 201);
    }

    @Test
    void rejectsAnUndeclaredAttribute() throws Exception {
        JsonNode problem = perform(json("""
                {"sensor":109,"type":"temperature","value":1.2,"recorded_at":"%s","id":7}"""
                .formatted(NOW.minusSeconds(540))), 400);
        assertEquals("id", problem.get("field").asString());
        assertEquals("the body does not declare 'id'; a reading carries sensor, type, value and recorded_at",
                problem.get("detail").asString());
        assertContract(problem, "unknown-attribute", false);
    }

    @Test
    void storesTheInstantFlooredInCodeNotReshapedByTheColumn() throws Exception {
        // the whole path in one assertion: the fraction is cut by the request record, and the column
        // stores exactly that. Rounding by the store would show .123457 here, not .123
        Instant sent = NOW.minusSeconds(1200).plusNanos(123_456_789);
        perform(reading(111, "temperature", "1.2", sent), 201);

        assertEquals(sent.truncatedTo(ChronoUnit.MILLIS),
                jdbc.queryForObject("SELECT recorded_at FROM measurement WHERE sensor_id = 111",
                        OffsetDateTime.class).toInstant());
    }

    @Test
    void rejectsARepeatedReading() throws Exception {
        Instant at = NOW.minusSeconds(600);
        var body = reading(110, "temperature", "1.2", at);
        perform(body, 201);
        // the instant is named, and it is the one stored: a body finer than a millisecond would be
        // truncated, so the caller can see which instant actually collided
        assertDetail(perform(body, 409),
                "a measurement of temperature for sensor 110 at " + at + " already exists");
    }

    @Test
    void rejectsABoundSentTwice() throws Exception {
        // Spring binds the first value of a repeated name and drops the rest: without the check the
        // second date would vanish and the answer would describe a window nobody asked for
        JsonNode problem = perform(get("/measurements?from=2026-12-01&from=2026-12-02&to=2026-12-02"), 400);

        assertEquals("'from' was sent 2 times; the window takes one 'from' date",
                problem.get("detail").asString());
        assertContract(problem, "invalid-value", false);
    }

    @Test
    void rejectsADayTheCalendarDoesNotHave() throws Exception {
        // 2026-02-31 is a date shape and no day: the format is fine, so the message has to say so
        JsonNode problem = perform(get("/measurements?from=2026-02-31&to=2026-03-02"), 400);

        assertEquals("'from' is not a real date: 2026-02-31 does not exist (2026-02 has 28 days)",
                problem.get("detail").asString());
        assertEquals("from", problem.get("parameter").asString());
        assertContract(problem, "invalid-parameter", false);
    }

    @Test
    void answersNotFoundWhenNoneOfTheNamedSensorsHasAReading() throws Exception {
        // no registry exists, so "exists" means "has a reading": none of these does
        JsonNode problem = perform(get("/measurements?sensor=999&sensor=-1"), 404);

        assertEquals("no readings exist for any of the sensors [999, -1]", problem.get("detail").asString());
        assertContract(problem, "not-found", false);
    }

    @Test
    void answersWithWhatTheSensorsThatDoExistHold() throws Exception {
        // one id that cannot exist is not the whole query: the sensors that do exist are answered
        JsonNode body = perform(get("/measurements?sensor=-1&sensor=19&type=clouds"), 200);

        assertTrue(body.get("results").size() > 0, body.toString());
        body.get("results").forEach(row -> assertEquals(19, row.get("sensor").asInt(), row.toString()));
    }

    @Test
    void rejectsAWindowLongerThanThirtyDays() throws Exception {
        LocalDate today = LocalDate.now(ZoneOffset.UTC);
        assertDetail(perform(get("/measurements?from={f}&to={t}",
                today.minusDays(30), today), 400),
                "the date window must span between 1 and 30 days, but covered 31");
    }

    @Test
    void rejectsABlankParameterValue() throws Exception {
        // blank is a client mistake, and each parameter says what omitting it would have meant
        assertDetail(perform(get("/measurements?sensor="), 400),
                "'sensor' has no value; omit it to include every sensor");
        assertDetail(perform(get("/measurements?type="), 400),
                "'type' has no value; omit it to mean every metric");
        assertDetail(perform(get("/measurements?aggregation="), 400),
                "'aggregation' has no value; omit it to mean the average over the range");
    }

    @Test
    void treatsBlankBoundsAsAbsent() throws Exception {
        // both blank is nobody sending them: the latest values, one point per series, no window
        JsonNode body = perform(get("/measurements?from=&to="), 200);
        assertTrue(body.get("from") == null && body.get("to") == null,
                "the latest answer carries no window: " + body);
        assertTrue(body.get("results") != null, body.toString());
        // one blank on its own is still a bound without its partner
        assertDetail(perform(get("/measurements?from=&to=" + LocalDate.now(ZoneOffset.UTC)), 400),
                "'to' was sent without 'from': the window has no defined start. Send both dates, "
                        + "or neither for the latest values.");
    }

    @Test
    void namesTheFirstBlankParameter() throws Exception {
        // both blank: 'type' is checked first, so the parameter reported does not depend on a map's order
        assertDetail(perform(get("/measurements?type=&aggregation="), 400),
                "'type' has no value; omit it to mean every metric");
    }

    @Test
    void rejectsAParameterTheQueryDoesNotTake() throws Exception {
        // an unknown body attribute is a 400; an unknown query parameter is the same mistake
        JsonNode problem = perform(get("/measurements?sensor=1&statistic=max"), 400);

        assertEquals("'statistic' is not a parameter of this query; it takes sensor, type, "
                + "aggregation, from, to", problem.get("detail").asString());
        assertEquals("urn:problem-type:invalid-value", problem.get("type").asString());
    }

    @Test
    void rejectsAnUnknownAggregation() throws Exception {
        assertDetail(perform(get("/measurements?aggregation=median&from=2026-12-01&to=2026-12-01"), 400),
                "unknown aggregation: median");
    }

    @Test
    void namesTheFieldWhenTheNumberIsTooLarge() throws Exception {
        // valid JSON, a value the field cannot hold: "the body is not valid JSON" would misdirect
        JsonNode problem = perform(json("""
                {"sensor":3000000000,"type":"clouds","value":1,"recorded_at":"2026-11-18T00:00:00Z"}"""), 400);

        assertEquals("sensor: the number is outside the range this field accepts",
                problem.get("detail").asString());
        assertEquals("sensor", problem.get("field").asString());
        assertEquals("urn:problem-type:invalid-value", problem.get("type").asString());
    }

    @Test
    void rejectsADecimalInAnIntegerField() throws Exception {
        // 7.9 is illegal data, not sensor 7 with the fraction discarded; the quoted form is the same
        // mistake. A JSON number that is not whole is named with its value; a quoted one is named as a
        // type the field does not take
        for (String sensor : new String[]{"7.9", "7.0", "\"7.9\""}) {
            JsonNode problem = perform(json("""
                    {"sensor":%s,"type":"clouds","value":1,"recorded_at":"2026-11-18T00:00:00Z"}"""
                    .formatted(sensor)), 400);

            String expectedDetail = sensor.startsWith("\"")
                    ? SENSOR_EXPECTATION
                    : "sensor: '" + sensor + "' is not a whole number written as a JSON integer";
            assertEquals(expectedDetail, problem.get("detail").asString());
            assertEquals("sensor", problem.get("field").asString());
            assertContract(problem, "invalid-value", false);
        }
    }

    @Test
    void refusesAValueOfTheWrongJsonType() throws Exception {
        // no scalar becomes another type: a quoted id is not an id, an epoch number is not a timestamp
        JsonNode quotedId = perform(json("""
                {"sensor":"8","type":"clouds","value":1,"recorded_at":"2026-11-17T06:00:00Z"}"""), 400);
        assertEquals(SENSOR_EXPECTATION, quotedId.get("detail").asString());
        assertEquals("sensor", quotedId.get("field").asString());

        // 1700000000 is a valid epoch, so Jackson would read it as 1970-01-20 without the strict deserializer
        JsonNode epoch = perform(json("""
                {"sensor":8,"type":"clouds","value":1,"recorded_at":1700000000}"""), 400);
        assertEquals("recorded_at: '1700000000' is not an instant; use ISO-8601 with an offset, "
                + "such as 2026-11-30T10:00:00Z", epoch.get("detail").asString());
        assertEquals("recorded_at", epoch.get("field").asString());

        JsonNode quotedValue = perform(json("""
                {"sensor":8,"type":"clouds","value":"1.5","recorded_at":"2026-11-17T06:00:00Z"}"""), 400);
        assertEquals("value: expects a number written as a JSON number, such as 12.5",
                quotedValue.get("detail").asString());
        assertEquals("value", quotedValue.get("field").asString());
    }

    @Test
    void rejectsAnUnconvertibleParameter() throws Exception {
        JsonNode problem = perform(get("/measurements?sensor=abc"), 400);
        assertEquals("sensor", problem.get("parameter").asString());
        assertEquals("'sensor' must be whole numbers, but was 'abc'", problem.get("detail").asString());
        assertContract(problem, "invalid-parameter", false);
    }

    /** Failures Spring raises before the controller: their bodies come from the base class, not this advice. */
    @Test
    void classifiesTheErrorsSpringRaisesItself() throws Exception {
        JsonNode unsupportedMethod = perform(patch("/measurements").contentType(APPLICATION_JSON).content("{}"), 405);
        assertContract(unsupportedMethod, "method-not-allowed", false);

        JsonNode unsupportedType = perform(post("/measurements").contentType(MediaType.TEXT_PLAIN).content("x"), 415);
        assertContract(unsupportedType, "unsupported-media-type", false);

        JsonNode noSuchPath = perform(get("/measurements/nope"), 404);
        assertContract(noSuchPath, "not-found", false);
    }

    /** One call, one status assertion, and the parsed ProblemDetail the caller would receive. */
    private JsonNode perform(MockHttpServletRequestBuilder request, int expectedStatus) throws Exception {
        MvcResult result = mockMvc.perform(request).andReturn();
        String body = result.getResponse().getContentAsString();
        assertEquals(expectedStatus, result.getResponse().getStatus(), body);
        return JSON.readTree(body);
    }

    /** Every problem states its class and whether sending the same request again could work. */
    private static void assertContract(JsonNode problem, String code, boolean retryable) {
        assertEquals("urn:problem-type:" + code, problem.get("type").asString());
        assertEquals(retryable, problem.get("retryable").asBoolean(), "retryable");
    }

    /** Boot omits the default type, so the detail and status are what a client actually sees. */
    private static void assertDetail(JsonNode problem, String detail) {
        assertEquals(detail, problem.get("detail").asString());
        assertTrue(problem.get("status").asInt() >= 400, "status");
    }

    private static MockHttpServletRequestBuilder reading(int sensor, String type, String value,
                                                         Instant recordedAt) {
        return json("""
                {"sensor":%d,"type":"%s","value":%s,"recorded_at":"%s"}"""
                .formatted(sensor, type, value, recordedAt));
    }

    private static MockHttpServletRequestBuilder json(String body) {
        return post("/measurements").contentType(APPLICATION_JSON).content(body);
    }
}
