package com.genesys.challenge.api;

import com.genesys.challenge.model.Measurement;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.http.MediaType.APPLICATION_JSON;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * The success path of the query endpoint: what a caller gets for the seeded fixture, the average a
 * range answers with when no statistic is named, the latest value of each series when no range is, and
 * where the day window puts a reading on a boundary.
 */
@SpringBootTest
@AutoConfigureMockMvc
class AggregationApiTests {

    private static final LocalDate TODAY = LocalDate.now(ZoneOffset.UTC);

    private static final ObjectMapper JSON = new ObjectMapper();

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private JdbcTemplate jdbc;

    @Test
    void averagesOneSensorAndOneMetric() throws Exception {
        LocalDate from = TODAY.minusDays(6);
        JsonNode body = aggregate("sensor=1&type=temperature&aggregation=average&from=" + from
                + "&to=" + TODAY);
        assertEquals(1, body.get("results").size(), body.toString());
        JsonNode row = body.get("results").get(0);
        assertEquals(1, row.get("sensor").asInt());
        assertEquals("temperature", row.get("metric").asString());
        assertEquals("average", row.get("statistic").asString());
        // the fixture is regenerated, so the expected mean comes from the column, not a literal
        Double expected = jdbc.queryForObject("SELECT AVG(measurement_value) FROM measurement"
                        + " WHERE sensor_id = 1 AND of = 'temperature' AND recorded_at >= ? AND recorded_at < ?",
                Double.class, utc(from.atStartOfDay(ZoneOffset.UTC).toInstant()),
                utc(TODAY.plusDays(1).atStartOfDay(ZoneOffset.UTC).toInstant()));
        assertTrue(Math.abs(expected - row.get("value").asDouble()) < 1e-6,
                expected + " vs " + row.get("value"));
    }

    @Test
    void reportsEverySensorAndEveryMetricWhenNoFilterIsGiven() throws Exception {
        // no statistic named: the range answers with the average the requirement asks for
        JsonNode body = aggregate("from=" + TODAY.minusDays(6) + "&to=" + TODAY);
        List<String> pairs = new ArrayList<>();
        body.get("results").forEach(row ->
                pairs.add(row.get("sensor").asInt() + ":" + row.get("metric").asString()));
        // rows posted by the other test class are in this window too, so assert presence only
        assertTrue(pairs.contains("1:temperature"), pairs.toString());
        assertTrue(pairs.contains("1:humidity"), pairs.toString());
        assertTrue(pairs.contains("2:temperature"), pairs.toString());
        body.get("results").forEach(row -> assertEquals("average", row.get("statistic").asString()));
    }

    @Test
    void rejectsABlankSensorIdInsteadOfTreatingItAsEverySensor() throws Exception {
        // the parameter's absence means all sensors; sent with no value it names no id, which is a
        // mistake rather than a second way to ask for all of them
        MvcResult result = mockMvc.perform(get("/measurements?sensor=&aggregation=average&from=" + TODAY
                        + "&to=" + TODAY))
                .andExpect(status().isBadRequest())
                .andReturn();
        JsonNode problem = JSON.readTree(result.getResponse().getContentAsString());
        assertEquals("'sensor' has no value; omit it to include every sensor",
                problem.get("detail").asString());
    }

    @Test
    void returnsNoRowsForAWindowWithoutReadings() throws Exception {
        // four months back: inside the accepted span, well before the fixture's 30 days
        JsonNode body = aggregate("from=" + TODAY.minusDays(120) + "&to=" + TODAY.minusDays(119)
                + "&aggregation=average");
        assertEquals(0, body.get("results").size(), body.toString());
    }

    @Test
    void echoesTheWindowTheCallerAskedFor() throws Exception {
        LocalDate from = TODAY.minusDays(3);
        JsonNode body = aggregate("from=" + from + "&to=" + TODAY + "&aggregation=average");
        assertEquals(from.toString(), body.get("from").asString());
        assertEquals(TODAY.toString(), body.get("to").asString());
    }

    @Test
    void oneRowPerStatisticEvenWhenAStatisticIsRepeated() throws Exception {
        JsonNode body = aggregate("sensor=1&type=temperature&from=" + TODAY + "&to=" + TODAY
                + "&aggregation=min&aggregation=MIN");
        assertEquals(1, body.get("results").size(), body.toString());
        assertEquals("min", body.get("results").get(0).get("statistic").asString());
    }

    @Test
    void servesAllFourStatisticsInOneCall() throws Exception {
        JsonNode body = aggregate("sensor=1&type=temperature&from=" + TODAY + "&to=" + TODAY
                + "&aggregation=min&aggregation=max&aggregation=sum&aggregation=average");
        assertEquals(4, body.get("results").size(), body.toString());
        List<String> statistics = new ArrayList<>();
        body.get("results").forEach(row -> statistics.add(row.get("statistic").asString()));
        assertEquals(List.of("min", "max", "sum", "average"), statistics);
    }

    @Test
    void matchesLabelsIgnoringCase() throws Exception {
        JsonNode body = aggregate("sensor=1&type=TEMPERATURE&aggregation=Average&from=" + TODAY
                + "&to=" + TODAY);
        assertEquals(1, body.get("results").size(), body.toString());
        assertEquals("temperature", body.get("results").get(0).get("metric").asString());
    }

    @Test
    void countsAReadingOnItsOwnDayAndNotOnTheNext() throws Exception {
        Instant at = Instant.now().minus(2, ChronoUnit.HOURS).truncatedTo(ChronoUnit.MILLIS);
        String body = """
                {"sensor":601,"type":"temperature","value":4.5,"recorded_at":"%s"}""".formatted(at);
        mockMvc.perform(post("/measurements").contentType(APPLICATION_JSON).content(body))
                .andExpect(status().isCreated());
        LocalDate day = at.atZone(ZoneOffset.UTC).toLocalDate();

        JsonNode ownDay = aggregate("sensor=601&from=" + day + "&to=" + day + "&aggregation=average");
        assertEquals(1, ownDay.get("results").size(), ownDay.toString());

        JsonNode dayBefore = aggregate("sensor=601&from=" + day.minusDays(1) + "&to=" + day.minusDays(1)
                + "&aggregation=average");
        assertEquals(0, dayBefore.get("results").size(), dayBefore.toString());
    }

    @Test
    void answersWithTheLatestValueOfEachSeriesWhenNoDateIsGiven() throws Exception {
        // two readings of one series, five days apart: with no range the newer one alone is the answer
        LocalDate older = TODAY.minusDays(5);
        LocalDate newer = TODAY.minusDays(1);
        Instant olderAt = older.atStartOfDay(ZoneOffset.UTC).toInstant().plusSeconds(60);
        Instant newerAt = newer.atStartOfDay(ZoneOffset.UTC).toInstant().plusSeconds(60);
        mockMvc.perform(post("/measurements").contentType(APPLICATION_JSON)
                        .content("""
                                {"sensor":602,"type":"temperature","value":4.5,"recorded_at":"%s"}""".formatted(olderAt)))
                .andExpect(status().isCreated());
        mockMvc.perform(post("/measurements").contentType(APPLICATION_JSON)
                        .content("""
                                {"sensor":602,"type":"temperature","value":7.5,"recorded_at":"%s"}""".formatted(newerAt)))
                .andExpect(status().isCreated());

        JsonNode body = aggregate("sensor=602");

        // one point per series, not a day's history: the newest reading, with no window in the envelope
        assertEquals(1, body.get("results").size(), body.toString());
        JsonNode row = body.get("results").get(0);
        assertEquals(7.5, row.get("value").asDouble(), 1e-9);
        assertEquals(newerAt.toString(), row.get("recorded_at").asString());
        assertTrue(body.get("from") == null && body.get("to") == null,
                "the latest answer carries no window: " + body);
        assertTrue(row.get("statistic") == null, "the latest value is not a statistic: " + row);
    }

    @Test
    void rejectsAStatisticWithoutADateRange() throws Exception {
        // a statistic is a statement about a range; over a single latest point there is nothing to compute
        MvcResult result = mockMvc.perform(get("/measurements?sensor=1&aggregation=average"))
                .andExpect(status().isBadRequest())
                .andReturn();
        assertEquals("'aggregation' needs a date range: send 'from' and 'to', or omit it for the latest values",
                JSON.readTree(result.getResponse().getContentAsString()).get("detail").asString());
    }

    @Test
    void rejectsAQueryWithOnlyOneBound() throws Exception {
        // no defined other end, so there is no answer to give rather than a guess to defend
        MvcResult onlyEnd = mockMvc.perform(get("/measurements?sensor=1&to=" + TODAY))
                .andExpect(status().isBadRequest())
                .andReturn();
        assertEquals("'to' was sent without 'from': the window has no defined start. Send both dates, "
                        + "or neither for the latest values.",
                JSON.readTree(onlyEnd.getResponse().getContentAsString()).get("detail").asString());

        MvcResult onlyStart = mockMvc.perform(get("/measurements?sensor=1&from=" + TODAY))
                .andExpect(status().isBadRequest())
                .andReturn();
        assertEquals("'from' was sent without 'to': the window has no defined end. Send both dates, "
                        + "or neither for the latest values.",
                JSON.readTree(onlyStart.getResponse().getContentAsString()).get("detail").asString());
    }

    @Test
    void rejectsAnUnknownTypeOnAQuery() throws Exception {
        MvcResult result = mockMvc.perform(get("/measurements?type=smog&from=" + TODAY.minusDays(1)
                        + "&to=" + TODAY))
                .andExpect(status().isBadRequest())
                .andReturn();
        assertEquals("'type' must be one of " + Measurement.Of.LABELS + ", not 'smog'",
                JSON.readTree(result.getResponse().getContentAsString()).get("detail").asString());
    }

    @Test
    void rejectsATimeOfDayInTheWindow() throws Exception {
        MvcResult result = mockMvc.perform(get("/measurements?from=2026-11-30T10:00:00Z&to=2026-12-01"))
                .andExpect(status().isBadRequest())
                .andReturn();
        JsonNode problem = JSON.readTree(result.getResponse().getContentAsString());
        assertEquals("'from' must be an ISO-8601 date with no time of day, such as 2026-11-30, "
                + "but was '2026-11-30T10:00:00Z'", problem.get("detail").asString());
        assertEquals("from", problem.get("parameter").asString());
    }

    @Test
    void rejectsAWindowBeforeTheEpoch() throws Exception {
        MvcResult result = mockMvc.perform(get("/measurements?from=1969-12-31&to=1970-01-01"))
                .andExpect(status().isBadRequest())
                .andReturn();
        assertEquals("the date window must start on or after 1970-01-01",
                JSON.readTree(result.getResponse().getContentAsString()).get("detail").asString());
    }

    @Test
    void rejectsAWindowLongerThanThirtyDays() throws Exception {
        MvcResult result = mockMvc.perform(get("/measurements?from=" + TODAY.minusDays(30)
                        + "&to=" + TODAY))
                .andExpect(status().isBadRequest())
                .andReturn();
        assertEquals("the date window must span between 1 and 30 days, but covered 31",
                JSON.readTree(result.getResponse().getContentAsString()).get("detail").asString());
    }

    @Test
    void refusesToAnswerOverAReadingItCannotName() throws Exception {
        // a row no writer in this build would produce: the query must fail, not answer with less data.
        // dated 2000 so no other test's window can see it, and removed afterwards because the
        // unfiltered latest query would see it — a row this build cannot name poisons every later read
        Instant ancient = Instant.parse("2000-01-01T00:00:00Z");
        jdbc.update("INSERT INTO measurement (recorded_at, sensor_id, measurement_value, of) VALUES (?, 99, 5.0, 'Smog')",
                OffsetDateTime.ofInstant(ancient, ZoneOffset.UTC));
        try {
            MvcResult result = mockMvc.perform(get("/measurements?from=1999-12-31&to=2000-01-02&aggregation=average"))
                    .andExpect(status().isInternalServerError())
                    .andReturn();
            JsonNode problem = JSON.readTree(result.getResponse().getContentAsString());
            assertEquals("urn:problem-type:unreadable-data", problem.get("type").asString());
            assertEquals(false, problem.get("retryable").asBoolean(), "a retry cannot fix stored data");
        } finally {
            jdbc.update("DELETE FROM measurement WHERE of = 'Smog'");
        }
    }

    private static OffsetDateTime utc(Instant instant) {
        return OffsetDateTime.ofInstant(instant, ZoneOffset.UTC);
    }

    private JsonNode aggregate(String query) throws Exception {
        MvcResult result = mockMvc.perform(get("/measurements?" + query))
                .andExpect(status().isOk())
                .andReturn();
        return JSON.readTree(result.getResponse().getContentAsString());
    }

    @Test
    void averagesByDefaultWhenNoStatisticIsNamed() throws Exception {
        Instant at = Instant.now().minus(1, ChronoUnit.HOURS).truncatedTo(ChronoUnit.MILLIS);
        mockMvc.perform(post("/measurements").contentType(APPLICATION_JSON)
                        .content("""
                                {"sensor":603,"type":"humidity","value":42.5,"recorded_at":"%s"}""".formatted(at)))
                .andExpect(status().isCreated());
        LocalDate day = at.atZone(ZoneOffset.UTC).toLocalDate();

        JsonNode body = aggregate("sensor=603&type=humidity&from=" + day + "&to=" + day);

        // a range answers with a statistic, and the statistic it answers with by default is the average
        assertEquals(day.toString(), body.get("from").asString());
        JsonNode results = body.get("results");
        assertEquals(1, results.size(), body.toString());
        JsonNode row = results.get(0);
        assertEquals(603, row.get("sensor").asInt());
        assertEquals("humidity", row.get("metric").asString());
        assertEquals("average", row.get("statistic").asString());
        assertEquals(42.5, row.get("value").asDouble(), 1e-9);
    }

    @Test
    void answersNotFoundWhenNoneOfTheNamedSensorsExists() throws Exception {
        // existence is a property of the data, so the absence does not depend on the mode
        MvcResult result = mockMvc.perform(get("/measurements?sensor=999"))
                .andExpect(status().isNotFound())
                .andReturn();

        JsonNode problem = JSON.readTree(result.getResponse().getContentAsString());
        assertEquals("urn:problem-type:not-found", problem.get("type").asString());
        assertEquals("no readings exist for any of the sensors [999]", problem.get("detail").asString());
    }

    @Test
    void listsTheLatestValueOfEverySeriesWhenNoFilterIsGiven() throws Exception {
        JsonNode body = aggregate("");

        List<String> pairs = new ArrayList<>();
        body.get("results").forEach(row -> {
            assertEquals(false, row.get("sensor") == null, row.toString());
            assertEquals(false, row.get("type") == null, row.toString());
            assertEquals(false, row.get("recorded_at") == null, row.toString());
            pairs.add(row.get("sensor").asInt() + ":" + row.get("type").asString());
        });
        // one point per (sensor, metric): the seeded fixture alone is 3 sensors across its metrics
        assertEquals(pairs.size(), new java.util.LinkedHashSet<>(pairs).size(), pairs.toString());
        assertTrue(pairs.size() >= 24, pairs.toString());
    }
}
