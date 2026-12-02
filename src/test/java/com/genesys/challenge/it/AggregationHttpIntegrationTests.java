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
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Querying the seeded fixture through the running server: what a caller receives over HTTP, the days
 * the server reports when none were asked for, and which day a reading on a boundary falls on. The
 * fixture is 30 days of hourly readings for eight metrics at three sensors.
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
    void answersForEverySeededSensorAndMetricWhenNoFilterIsGiven() {
        JsonNode body = get("sensor=1&sensor=2&sensor=3&aggregation=average");

        Set<String> pairs = new LinkedHashSet<>();
        body.get("results").forEach(row -> pairs.add(row.get("sensor").asInt() + "|" + row.get("metric").asString()));
        assertEquals(24, pairs.size(), pairs.toString());
        assertTrue(pairs.contains("1|temperature") && pairs.contains("3|wind_speed"), pairs.toString());

        // no dates asked for: one day, the day of the newest reading, and both ends are dates
        LocalDate from = LocalDate.parse(body.get("from").asString());
        LocalDate to = LocalDate.parse(body.get("to").asString());
        assertEquals(from, to, body.toString());
        assertTrue(!to.isAfter(TODAY), "the default window ends at the data, not the future: " + to);
    }

    @Test
    void filtersToOneSensorAndOneMetric() {
        JsonNode body = get("sensor=1&type=temperature&aggregation=average");

        assertEquals(1, body.get("results").size(), body.toString());
        JsonNode row = body.get("results").get(0);
        assertEquals(1, row.get("sensor").asInt());
        assertEquals("temperature", row.get("metric").asString());
        assertEquals("average", row.get("statistic").asString());
        double value = row.get("value").asDouble();
        assertTrue(value > -89.2 && value < 54.0, row.toString());
    }

    @Test
    void servesAllFourStatisticsInOneCall() {
        JsonNode body = get("sensor=1&type=temperature"
                + "&aggregation=min&aggregation=max&aggregation=sum&aggregation=average");

        assertEquals(4, body.get("results").size(), body.toString());
        Set<String> statistics = new LinkedHashSet<>();
        body.get("results").forEach(row -> statistics.add(row.get("statistic").asString()));
        assertEquals(Set.of("min", "max", "sum", "average"), statistics, statistics.toString());
    }

    @Test
    void matchesTheTypeLabelRegardlessOfCase() {
        assertEquals(1, get("sensor=1&type=TEMPERATURE&aggregation=average").get("results").size());

        // no statistic: the readings themselves, still filtered by the label, ignoring case
        JsonNode readings = get("sensor=1&type=TEMPERATURE&from=" + TODAY + "&to=" + TODAY);
        assertTrue(readings.get("results").size() > 0, readings.toString());
        readings.get("results").forEach(row -> assertEquals("temperature", row.get("type").asString()));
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
