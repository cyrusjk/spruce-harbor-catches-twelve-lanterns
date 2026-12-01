package com.genesys.challenge.api;

import com.genesys.challenge.store.Store;
import tools.jackson.databind.exc.InvalidFormatException;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.ProblemDetail;
import org.springframework.web.server.ResponseStatusException;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

/**
 * The error contract itself: every failure carries a class and a recovery statement, and the class
 * decides the statement. Plain unit tests — the advice is the unit, and driving it through HTTP for
 * each of five shapes would prove less and cost more.
 */
class ErrorContractTests {

    private final RequestErrorHandler handler = new RequestErrorHandler();

    @Test
    void reportsAStoreFailureAsItsOwnClassAndNotAsCorruptData() {
        // a rejected statement is a defect in this build; saying "the stored data is corrupt" would
        // send an operator to the rows instead of to the code
        ProblemDetail problem = handler.storeFailure(
                new Store.FailureException("the latest recorded_at query failed", null));

        assertEquals(500, problem.getStatus());
        assertEquals("urn:problem-type:store-failure", problem.getType().toString());
        assertEquals(Boolean.FALSE, retryable(problem));
        assertEquals("the store could not complete the request; the failure is in this service, not "
                + "in the request, and has been logged", problem.getDetail());
    }

    @Test
    void marksATemporaryOutageAsRetryable() {
        ProblemDetail problem = handler.unavailable(
                new Store.TransientException("no connection", new IllegalStateException("connect refused")));

        assertEquals(503, problem.getStatus());
        assertEquals("urn:problem-type:unavailable", problem.getType().toString());
        assertEquals(Boolean.TRUE, retryable(problem));
        // no Retry-After: the length of an outage is not knowable here
        assertNull(problem.getProperties().get("retry_after"));
    }

    @Test
    void marksStoredDataThatCannotBeReadAsPermanent() {
        ProblemDetail problem = handler.corruptData(new Store.CorruptDataException("cannot map: Smog"));

        assertEquals(500, problem.getStatus());
        assertEquals("urn:problem-type:unreadable-data", problem.getType().toString());
        assertEquals(Boolean.FALSE, retryable(problem));
    }

    @Test
    void marksADuplicateAsPermanent() {
        // retrying the same body can only produce the same 409; the client has to change recorded_at
        ProblemDetail problem = handler.statusException(
                new ResponseStatusException(HttpStatus.CONFLICT, "already exists"));

        assertEquals(409, problem.getStatus());
        assertEquals("urn:problem-type:duplicate", problem.getType().toString());
        assertEquals(Boolean.FALSE, retryable(problem));
    }

    @Test
    void marksAnInvalidValueAsPermanent() {
        ProblemDetail problem = handler.statusException(new ResponseStatusException(HttpStatus.BAD_REQUEST,
                "value for temperature must be between -98.12 and 59.4 °C, but was 100"));

        assertEquals(400, problem.getStatus());
        assertEquals("urn:problem-type:invalid-value", problem.getType().toString());
        assertEquals(Boolean.FALSE, retryable(problem));
        assertEquals("value for temperature must be between -98.12 and 59.4 °C, but was 100", problem.getDetail());
    }

    @Test
    void describesAValueInTheVocabularyOfItsField() {
        assertEquals("value: 'warm' is not a number",
                RequestErrorHandler.describe("value", wrong("warm", BigDecimal.class)));
        assertEquals("sensor: 'many' is not a whole number written as a JSON integer",
                RequestErrorHandler.describe("sensor", wrong("many", int.class)));
        assertEquals("recorded_at: 'yesterday' is not an instant; use ISO-8601 with an offset, "
                + "such as 2026-11-30T10:00:00Z", RequestErrorHandler.describe("recorded_at",
                wrong("yesterday", Instant.class)));
        // a field with no vocabulary of its own, and a path with no field at all
        assertEquals("when: 'x' does not fit this field",
                RequestErrorHandler.describe("when", wrong("x", LocalDate.class)));
        assertEquals("the body: 'x' does not fit this field", RequestErrorHandler.describe(null,
                wrong("x", null)));
    }

    @Test
    void marksAnUnexpectedFailureAsPermanentAndNamesItForTheLog() {
        ProblemDetail problem = handler.unexpected(new IllegalStateException("boom"));

        assertEquals(500, problem.getStatus());
        assertEquals("urn:problem-type:unexpected", problem.getType().toString());
        assertEquals(Boolean.FALSE, retryable(problem));
        assertNotNull(problem.getProperties().get("error_id"), "an error id the caller can quote");
    }

    @Test
    void namesEveryClassOfFailureTheStatusTableCovers() {
        assertEquals("invalid-value", RequestErrorHandler.code(HttpStatus.BAD_REQUEST));
        assertEquals("unauthenticated", RequestErrorHandler.code(HttpStatus.UNAUTHORIZED));
        assertEquals("forbidden", RequestErrorHandler.code(HttpStatus.FORBIDDEN));
        assertEquals("not-found", RequestErrorHandler.code(HttpStatus.NOT_FOUND));
        assertEquals("method-not-allowed", RequestErrorHandler.code(HttpStatus.METHOD_NOT_ALLOWED));
        assertEquals("not-acceptable", RequestErrorHandler.code(HttpStatus.NOT_ACCEPTABLE));
        assertEquals("duplicate", RequestErrorHandler.code(HttpStatus.CONFLICT));
        assertEquals("unsupported-media-type", RequestErrorHandler.code(HttpStatus.UNSUPPORTED_MEDIA_TYPE));
        assertEquals("too-many-requests", RequestErrorHandler.code(HttpStatus.TOO_MANY_REQUESTS));
        assertEquals("unavailable", RequestErrorHandler.code(HttpStatus.SERVICE_UNAVAILABLE));
        assertEquals("unexpected", RequestErrorHandler.code(HttpStatus.INTERNAL_SERVER_ERROR));
        // a 4xx nobody has a case for still gets a class rather than a bare status
        assertEquals("rejected", RequestErrorHandler.code(HttpStatusCode.valueOf(418)));
    }

    @Test
    void describesAQueryParameterInTheApisTerms() {
        // a date parameter, sent once
        assertEquals("'from' must be an ISO-8601 date with no time of day, such as 2026-11-30, "
                        + "but was 'yesterday'",
                RequestErrorHandler.wrongParameter("from", "yesterday", LocalDate.class,
                        new DateTimeParseException("nope", "yesterday", 0)));
        // the same failure for a parameter that does take a time
        assertEquals("'recorded_at' must be an ISO-8601 instant with an offset, "
                        + "such as 2026-11-30T10:00:00Z, but was 'yesterday'",
                RequestErrorHandler.wrongParameter("recorded_at", "yesterday", Instant.class,
                        new DateTimeParseException("nope", "yesterday", 0)));
        // a repeatable parameter, sent once and sent twice: the second has no single value to quote
        assertEquals("'sensor' must be whole numbers, but was 'abc'",
                RequestErrorHandler.wrongParameter("sensor", "abc", List.class,
                        new NumberFormatException("For input string: \"abc\"")));
        assertEquals("'sensor' must be whole numbers",
                RequestErrorHandler.wrongParameter("sensor", List.of(1, "abc"), List.class,
                        new NumberFormatException("For input string: \"abc\"")));
        // an array parameter takes the same "one or more" wording
        assertEquals("'from' must be one or more ISO-8601 dates with no time of day, "
                        + "such as 2026-11-30",
                RequestErrorHandler.wrongParameter("from", LocalDate[].class.cast(new LocalDate[0]),
                        LocalDate[].class, new DateTimeParseException("nope", "x", 0)));
        // a conversion failure with no vocabulary of its own
        assertEquals("'sensor' has a value this parameter cannot take",
                RequestErrorHandler.wrongParameter("sensor", "abc", Integer.class,
                        new IllegalStateException("nope")));
    }

    private static InvalidFormatException wrong(Object value, Class<?> target) {
        return InvalidFormatException.from(null, "not a value this field accepts", value, target);
    }

    private static Object retryable(ProblemDetail problem) {
        Map<String, Object> properties = problem.getProperties();
        assertNotNull(properties, "every problem states whether it is retryable");
        return properties.get("retryable");
    }
}
