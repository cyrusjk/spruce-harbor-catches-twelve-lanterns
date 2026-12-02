package com.genesys.challenge.it;

import com.genesys.challenge.it.ApiCalls.Reply;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import tools.jackson.databind.JsonNode;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.LinkedHashSet;
import java.util.Set;

import static com.genesys.challenge.it.ApiCalls.reading;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Querying the seeded fixture through the running server: what a caller receives over HTTP, the latest
 * value of each series when no range is asked for, and which day a reading on a boundary falls on. The
 * fixture is 30 days of readings for 24 sensors, each carrying one metric from its own place.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class AggregationHttpIntegrationTests {

    private static final LocalDate TODAY = LocalDate.now(ZoneOffset.UTC);

    @LocalServerPort
    private int port;

    private JsonNode get(String query) {
        Reply response = ApiCalls.get(port, "/measurements?" + query);
        assertEquals(200, response.status(), response.body());
        return response.json();
    }

    @Test
    void answersWithTheLatestValueOfEverySeededSeriesWhenNoFilterIsGiven() {
        // the fixture's sensors, named: other tests post readings for sensors of their own
        StringBuilder everyFixtureSensor = new StringBuilder("sensor=1");
        for (int sensor = 2; sensor <= 24; sensor++) {
            everyFixtureSensor.append("&sensor=").append(sensor);
        }
        JsonNode body = get(everyFixtureSensor.toString());

        Set<String> pairs = new LinkedHashSet<>();
        body.get("results").forEach(row -> {
            pairs.add(row.get("sensor").asInt() + "|" + row.get("type").asString());
            // a latest value, not a statistic over a window
            assertNull(row.get("statistic"), row.toString());
            assertTrue(row.get("recorded_at") != null, row.toString());
        });
        assertEquals(24, pairs.size(), pairs.toString());
        assertTrue(pairs.contains("1|temperature") && pairs.contains("10|wind_speed"), pairs.toString());
        // no range was asked for, so none is reported
        assertNull(body.get("from"), body.toString());
        assertNull(body.get("to"), body.toString());
    }

    @Test
    void filtersToOneSensorAndOneMetric() {
        JsonNode body = get("sensor=1&type=temperature");

        assertEquals(1, body.get("results").size(), body.toString());
        JsonNode row = body.get("results").get(0);
        assertEquals(1, row.get("sensor").asInt());
        assertEquals("temperature", row.get("type").asString());
        double value = row.get("value").asDouble();
        assertTrue(value > -89.2 && value < 54.0, row.toString());
    }

    @Test
    void servesAllFourStatisticsInOneCall() {
        JsonNode body = get("sensor=1&type=temperature&from=" + TODAY + "&to=" + TODAY
                + "&aggregation=min&aggregation=max&aggregation=sum&aggregation=average");

        assertEquals(4, body.get("results").size(), body.toString());
        Set<String> statistics = new LinkedHashSet<>();
        body.get("results").forEach(row -> statistics.add(row.get("statistic").asString()));
        assertEquals(Set.of("min", "max", "sum", "average"), statistics, statistics.toString());
    }

    @Test
    void answersWithTheAverageWhenNoStatisticIsNamed() {
        JsonNode body = get("sensor=1&type=temperature&from=" + TODAY + "&to=" + TODAY);

        assertEquals(1, body.get("results").size(), body.toString());
        assertEquals("average", body.get("results").get(0).get("statistic").asString());
    }

    @Test
    void matchesTheTypeLabelRegardlessOfCase() {
        assertEquals(1, get("sensor=1&type=TEMPERATURE&from=" + TODAY + "&to=" + TODAY)
                .get("results").size());

        // filtered by the label, ignoring case, and the row names the metric as the API publishes it
        JsonNode averages = get("sensor=1&type=TEMPERATURE&from=" + TODAY + "&to=" + TODAY
                + "&aggregation=max");
        assertEquals(1, averages.get("results").size(), averages.toString());
        assertEquals("temperature", averages.get("results").get(0).get("metric").asString());
    }

    @Test
    void reportsTheNewestReadingOfEachSeriesWhenNoRangeIsGiven() {
        // two readings of one series, a day apart, written over HTTP: only the newer one is the answer
        Instant older = TODAY.minusDays(3).atStartOfDay(ZoneOffset.UTC).toInstant();
        Instant newer = TODAY.minusDays(2).atStartOfDay(ZoneOffset.UTC).toInstant();
        assertEquals(201, ApiCalls.postJson(port, reading(94, "clouds", "20", older)).status());
        assertEquals(201, ApiCalls.postJson(port, reading(94, "clouds", "90", newer)).status());

        JsonNode body = get("sensor=94&type=clouds");

        assertEquals(1, body.get("results").size(), body.toString());
        assertEquals(90.0, body.get("results").get(0).get("value").asDouble(), 1e-9);
        assertEquals(newer.toString(), body.get("results").get(0).get("recorded_at").asString());
    }

    @Test
    void rejectsAStatisticWithoutADateRange() {
        Reply response = ApiCalls.get(port, "/measurements?sensor=1&aggregation=average");

        assertEquals(400, response.status(), response.body());
        assertEquals("urn:problem-type:invalid-value", response.json().get("type").asString());
        assertEquals("'aggregation' needs a date range: send 'from' and 'to', or omit it for the latest values",
                response.json().get("detail").asString());
    }

    @Test
    void answersAnEmptyListForAWindowCoveringNoReadings() {
        JsonNode body = get("from=" + TODAY.minusDays(120) + "&to=" + TODAY.minusDays(119)
                + "&aggregation=average");

        assertEquals(0, body.get("results").size(), body.toString());
        assertEquals(TODAY.minusDays(120).toString(), body.get("from").asString());
        assertEquals(TODAY.minusDays(119).toString(), body.get("to").asString());
    }

    @Test
    void coversBothEndsOfADayAndNothingOutsideIt() {
        // written over HTTP, so the query reads exactly what an insert stored
        LocalDate day = TODAY.minusDays(11);
        Instant start = day.atStartOfDay(ZoneOffset.UTC).toInstant();
        Instant lastMillisecond = day.plusDays(1).atStartOfDay(ZoneOffset.UTC).toInstant().minusMillis(1);
        Instant nextMidnight = start.plusSeconds(86_400);

        assertEquals(201, ApiCalls.postJson(port, reading(93, "clouds", "40", start)).status());
        assertEquals(201, ApiCalls.postJson(port, reading(93, "clouds", "60", lastMillisecond)).status());
        assertEquals(201, ApiCalls.postJson(port, reading(93, "clouds", "80", nextMidnight)).status());

        JsonNode ownDay = get("sensor=93&from=" + day + "&to=" + day
                + "&aggregation=min&aggregation=max");
        assertEquals(2, ownDay.get("results").size(), ownDay.toString());
        ownDay.get("results").forEach(row -> assertTrue(
                row.get("statistic").asString().equals("min")
                        ? row.get("value").asDouble() == 40.0
                        : row.get("value").asDouble() == 60.0, row.toString()));

        JsonNode nextDay = get("sensor=93&from=" + day.plusDays(1) + "&to=" + day.plusDays(1)
                + "&aggregation=max");
        assertEquals(1, nextDay.get("results").size(), nextDay.toString());
        assertEquals(80.0, nextDay.get("results").get(0).get("value").asDouble(), 1e-9);
    }

    @Test
    void rejectsABlankSensorIdInsteadOfAnsweringForEverySensor() {
        // the parameter's absence is what means all sensors; 'sensor=' with no value is a mistake
        Reply response = ApiCalls.get(port, "/measurements?sensor=&from=" + TODAY + "&to=" + TODAY
                + "&aggregation=average");

        assertEquals(400, response.status(), response.body());
        assertEquals("urn:problem-type:invalid-value", response.json().get("type").asString());
        assertEquals("'sensor' has no value; omit it to include every sensor",
                response.json().get("detail").asString());
    }

    @Test
    void rejectsAWindowWithOnlyOneBound() {
        Reply onlyEnd = ApiCalls.get(port, "/measurements?to=" + TODAY);
        assertEquals(400, onlyEnd.status(), onlyEnd.body());
        assertEquals("urn:problem-type:invalid-value", onlyEnd.json().get("type").asString());
        assertTrue(onlyEnd.json().get("detail").asString().contains("no defined start"), onlyEnd.body());

        Reply onlyStart = ApiCalls.get(port, "/measurements?from=" + TODAY);
        assertEquals(400, onlyStart.status(), onlyStart.body());
        assertTrue(onlyStart.json().get("detail").asString().contains("no defined end"), onlyStart.body());
    }

    @Test
    void rejectsAWindowLongerThanThirtyDays() {
        Reply response = ApiCalls.get(port, "/measurements?from="
                + TODAY.minusDays(30) + "&to=" + TODAY);

        assertEquals(400, response.status(), response.body());
        assertEquals("urn:problem-type:invalid-value", response.json().get("type").asString());
        assertTrue(response.json().get("detail").asString().contains("date window"), response.body());
    }

    @Test
    void rejectsATimeOfDayInTheWindow() {
        Reply response = ApiCalls.get(port,
                "/measurements?from=2026-11-30T10:00:00Z&to=2026-12-01");

        assertEquals(400, response.status(), response.body());
        assertEquals("urn:problem-type:invalid-parameter", response.json().get("type").asString());
        assertTrue(response.json().get("detail").asString().contains("ISO-8601 date"),
                response.body());
    }

    @Test
    void rejectsAMetricNameTheApiDoesNotPublish() {
        Reply response = ApiCalls.get(port, "/measurements?type=wind");

        assertEquals(400, response.status(), response.body());
        String detail = response.json().get("detail").asString();
        assertTrue(detail.contains("type") && detail.contains("wind"), detail);
    }
}
