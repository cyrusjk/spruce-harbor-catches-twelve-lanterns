package com.genesys.challenge.it;

import com.genesys.challenge.it.ApiCalls.Reply;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.test.web.server.LocalServerPort;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static com.genesys.challenge.it.ApiCalls.reading;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Recording a reading against the application as a process: a real servlet container on a real port,
 * a real H2 database, a real socket. What this adds over {@code MeasurementApiTests} is everything
 * between the client and the dispatcher — request parsing, media-type negotiation, the container's own
 * error responses, and two clients reaching the same row at once.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ExtendWith(OutputCaptureExtension.class)
class MeasurementHttpIntegrationTests {

    @LocalServerPort
    private int port;

    @Test
    void recordsAReadingAndReturnsItsId() {
        Instant at = Instant.now().minus(3, ChronoUnit.DAYS).truncatedTo(ChronoUnit.MILLIS);

        Reply response = ApiCalls.postJson(port, reading(91, "temperature", "12.5", at));

        assertEquals(201, response.status(), response.body());
        assertTrue(response.json().get("id").asInt() > 0, response.body());
        assertTrue(response.contentType().startsWith("application/json"), response.contentType());
    }

    @Test
    void rejectsARepeatedReadingWithAConflict() {
        Instant at = Instant.now().minus(4, ChronoUnit.DAYS).truncatedTo(ChronoUnit.MILLIS);
        String duplicate = reading(91, "temperature", "12.5", at);
        assertEquals(201, ApiCalls.postJson(port, duplicate).status());

        Reply response = ApiCalls.postJson(port, duplicate);

        assertEquals(409, response.status(), response.body());
        assertEquals("urn:problem-type:duplicate", response.json().get("type").asString());
        assertEquals(false, response.json().get("retryable").asBoolean());
        assertTrue(response.json().get("detail").asString().contains("already exists"), response.body());
    }

    @Test
    void resolvesTwoConcurrentWritesOfTheSameReadingToOneWinner() throws Exception {
        Instant at = Instant.now().minus(5, ChronoUnit.DAYS).truncatedTo(ChronoUnit.MILLIS);
        String duplicate = reading(91, "pressure", "1004.25", at);
        CyclicBarrier together = new CyclicBarrier(2);
        ExecutorService threads = Executors.newFixedThreadPool(2);
        try {
            List<Future<Integer>> attempts = new ArrayList<>();
            for (int i = 0; i < 2; i++) {
                attempts.add(threads.submit(() -> {
                    together.await(10, TimeUnit.SECONDS);
                    return ApiCalls.postJson(port, duplicate).status();
                }));
            }
            List<Integer> statuses = new ArrayList<>();
            for (Future<Integer> attempt : attempts) {
                statuses.add(attempt.get(20, TimeUnit.SECONDS));
            }
            statuses.sort(null);
            // the unique constraint decides, not a read-then-write: one insert lands, the other is refused
            assertEquals(List.of(201, 409), statuses, statuses.toString());
        } finally {
            threads.shutdownNow();
        }
    }

    @Test
    void rejectsAValueOutsideTheMetricsRange() {
        Reply response = ApiCalls.postJson(port,
                reading(91, "clouds", "140", Instant.now().minus(6, ChronoUnit.DAYS)));

        assertEquals(400, response.status(), response.body());
        assertEquals("urn:problem-type:invalid-value", response.json().get("type").asString());
        assertTrue(response.json().get("detail").asString().contains("between 0 and 100"), response.body());
    }

    @Test
    void rejectsAReadingMoreThanAMinuteInTheFuture() {
        Reply response = ApiCalls.postJson(port,
                reading(91, "temperature", "12.5", Instant.now().plus(2, ChronoUnit.MINUTES)));

        assertEquals(400, response.status(), response.body());
        assertTrue(response.json().get("detail").asString().contains("future"), response.body());
    }

    @Test
    void rejectsAnAttributeTheBodyDoesNotDeclare() {
        String body = "{\"sensor\":91,\"type\":\"temperature\",\"value\":1.5,\"recorded_at\":\""
                + Instant.now().minus(7, ChronoUnit.DAYS) + "\",\"bogus\":1}";

        Reply response = ApiCalls.postJson(port, body);

        assertEquals(400, response.status(), response.body());
        assertEquals("urn:problem-type:unknown-attribute", response.json().get("type").asString());
        assertEquals("bogus", response.json().get("field").asString());
    }

    @Test
    void rejectsAFloatOrQuotedSensorId() {
        // the rule the deployed jar has to enforce: a float is not a whole number because its fraction is
        // zero, and quoted text is not a number at all. Both are illegal data, not close calls
        String at = Instant.now().minus(7, ChronoUnit.DAYS).toString();
        for (String sensor : List.of("7.0", "7.7777", "\"7\"", "\"7.7777\"")) {
            Reply response = ApiCalls.postJson(port, "{\"sensor\":" + sensor
                    + ",\"type\":\"clouds\",\"value\":1,\"recorded_at\":\"" + at + "\"}");

            assertEquals(400, response.status(), sensor + ": " + response.body());
            assertEquals("sensor", response.json().get("field").asString(), response.body());
            assertEquals("urn:problem-type:invalid-value", response.json().get("type").asString(),
                    response.body());
            assertTrue(response.json().get("detail").asString()
                    .contains("whole number written as a JSON integer"), response.body());
        }
    }

    @Test
    void rejectsABodyThatIsNotJson() {
        Reply response = ApiCalls.postJson(port, "{\"sensor\":");

        assertEquals(400, response.status(), response.body());
        assertEquals("urn:problem-type:malformed-body", response.json().get("type").asString());
    }

    @Test
    void rejectsAContentTypeTheEndpointDoesNotRead() {
        Reply response = ApiCalls.post(port, "/measurements", "sensor=91", "text/plain");

        assertEquals(415, response.status(), response.body());
        assertEquals("urn:problem-type:unsupported-media-type", response.json().get("type").asString());
    }

    @Test
    void rejectsAMethodTheEndpointDoesNotServe() {
        Reply response = ApiCalls.send(port, "DELETE", "/measurements", null, java.util.Map.of());

        assertEquals(405, response.status(), response.body());
        assertEquals("urn:problem-type:method-not-allowed", response.json().get("type").asString());
    }

    @Test
    void logsTheNegativeSensorIdsItCannotAnswerFor(CapturedOutput output) {
        // an id no reading can carry is not a client error to refuse, but it must not pass unheard
        Reply response = ApiCalls.get(port, "/measurements?sensor=-1&sensor=-2");

        assertEquals(404, response.status(), response.body());
        assertTrue(output.getOut().contains("negative sensor ids, which no reading can carry: [-1, -2]"),
                output.getOut());
    }

    @Test
    void reportsTheDayThatCoversAReadingItJustStored() {
        // the write and the read are separate connections to the same database
        LocalDate day = LocalDate.now(ZoneOffset.UTC).minusDays(8);
        Instant at = day.atStartOfDay(ZoneOffset.UTC).toInstant().plusSeconds(5);
        assertEquals(201, ApiCalls.postJson(port, reading(92, "clouds", "60", at)).status());

        Reply response = ApiCalls.get(port, "/measurements?sensor=92&type=clouds&from="
                + day + "&to=" + day);

        assertEquals(200, response.status(), response.body());
        assertEquals(1, response.json().get("results").size(), response.body());
        assertEquals(day.toString(), response.json().get("from").asString(), response.body());
        assertEquals(day.toString(), response.json().get("to").asString(), response.body());
    }
}
