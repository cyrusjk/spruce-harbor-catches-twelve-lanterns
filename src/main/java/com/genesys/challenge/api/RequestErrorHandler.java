package com.genesys.challenge.api;

import com.genesys.challenge.store.Store;
import lombok.extern.slf4j.Slf4j;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.context.request.WebRequest;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.servlet.mvc.method.annotation.ResponseEntityExceptionHandler;
import tools.jackson.core.JacksonException;
import tools.jackson.core.exc.InputCoercionException;
import tools.jackson.databind.exc.InvalidFormatException;
import tools.jackson.databind.exc.MismatchedInputException;
import tools.jackson.databind.exc.UnrecognizedPropertyException;

import java.math.BigDecimal;
import java.net.URI;
import java.time.DateTimeException;
import java.time.Instant;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.format.DateTimeParseException;
import java.util.List;
import java.util.UUID;

/**
 * Every error this service can produce, in one shape: a ProblemDetail that says what went wrong
 * ({@code detail}), where ({@code field} or {@code parameter}), what class of failure it is
 * ({@code type}) and whether sending the same request again could work ({@code retryable}).
 * <p>
 * Extending {@link ResponseEntityExceptionHandler} is what makes that hold for the failures raised
 * before a controller runs: Spring routes its own exceptions — 405, 415, 406, 404, an unreadable
 * through {@link #handleExceptionInternal}, so one override classifies them all.
 * <p>
 * {@code retryable} is the one statement about recovery a status code cannot make: 4xx means the
 * request is wrong (fix it), 503 means we are (wait), anything else means a defect (report it).
 */
@Slf4j
@Order(Ordered.HIGHEST_PRECEDENCE)
@RestControllerAdvice
class RequestErrorHandler extends ResponseEntityExceptionHandler {

    /** Stable, machine-readable identifiers. urn: because there is no page behind them to host. */
    private static final String TYPE = "urn:problem-type:";

    /**
     * The funnel every problem Spring builds itself passes through — 405, 415, 406, 404, an
     * unreadable body. Stamping here is what gives them the same class and retryability as the
     * errors this advice constructs; without it only the errors it builds by hand would be
     * classified. A null body (406, where the caller accepts no representation we could send) is
     * left alone, since a body there would not be deliverable.
     */
    @Override
    protected ResponseEntity<Object> createResponseEntity(Object body, HttpHeaders headers,
                                                          HttpStatusCode statusCode, WebRequest request) {
        if (body instanceof ProblemDetail problem) {
            stamp(problem, statusCode);
            // these are built by Spring, not by a handler below, so nothing else has logged them
            log.warn("rejected {} {}: {}", statusCode.value(), request.getDescription(false),
                    problem.getDetail());
        }
        return super.createResponseEntity(body, headers, statusCode, request);
    }

    /**
     * The body is valid JSON but does not fit the request record. This is the case a generic
     * "malformed request" hides: a date that is not an instant, a number that is text, a field the
     * record does not declare. Each names the field and what it expected.
     */
    @Override
    protected ResponseEntity<Object> handleHttpMessageNotReadable(HttpMessageNotReadableException ex,
                                                                  HttpHeaders headers, HttpStatusCode status,
                                                                  WebRequest request) {
        // the most specific cause is the DateTimeParseException under a Jackson error: walk to the
        // Jackson exception, which is the one that knows the field path and the value
        JacksonException cause = jacksonFailure(ex);
        ProblemDetail problem;
        if (cause instanceof UnrecognizedPropertyException unknown) {
            problem = problem(HttpStatus.BAD_REQUEST, "unknown-attribute",
                    "the body does not declare '" + unknown.getPropertyName()
                            + "'; a reading carries sensor, type, value and recorded_at");
            problem.setProperty("field", unknown.getPropertyName());
        } else if (cause instanceof InvalidFormatException wrong) {
            String field = fieldOf(wrong);
            problem = problem(HttpStatus.BAD_REQUEST, "invalid-value", describe(field, wrong));
            if (null != field) {
                problem.setProperty("field", field);
            }
        } else if (cause instanceof InputCoercionException outOfRange) {
            // a number too large for the field, such as a sensor id past Integer.MAX_VALUE: the body is
            // valid JSON, so saying so would send the caller looking for a missing brace
            String field = fieldOf(outOfRange);
            problem = problem(HttpStatus.BAD_REQUEST, "invalid-value",
                    null == field ? "a number is outside the range its field accepts"
                            : field + ": the number is outside the range this field accepts");
            if (null != field) {
                problem.setProperty("field", field);
            }
        } else if (cause instanceof MismatchedInputException wrong) {
            // a null where a primitive is declared, or a value of the wrong JSON type — a quoted number
            // for an id, an epoch number for a timestamp: the field is known, so name what it takes
            String field = fieldOf(wrong);
            problem = problem(HttpStatus.BAD_REQUEST, "invalid-value",
                    null == field ? "the body does not fit the request record"
                            : field + ": expects " + expected(wrong.getTargetType()));
            if (null != field) {
                problem.setProperty("field", field);
            }
        } else {
            problem = problem(HttpStatus.BAD_REQUEST, "malformed-body", "the body is not valid JSON");
        }
        log.warn("request body rejected: {}", problem.getDetail());
        return new ResponseEntity<>(problem, headers, HttpStatus.BAD_REQUEST);
    }

    @ExceptionHandler(MethodArgumentTypeMismatchException.class)
    ProblemDetail badParameter(MethodArgumentTypeMismatchException e) {
        String detail = wrongParameter(e.getName(), e.getValue(), e.getRequiredType(),
                e.getMostSpecificCause());
        log.warn("rejected {}", detail);
        ProblemDetail problem = problem(HttpStatus.BAD_REQUEST, "invalid-parameter", detail);
        problem.setProperty("parameter", e.getName());
        return problem;
    }

    /**
     * What the parameter expects, in the API's terms: "an ISO-8601 instant", never the Java type
     * doing the conversion. The failing value is not quoted back — for a repeated parameter it is a
     * list dump, and the caller knows what it sent. Package-private so the wording is unit tested.
     */
    static String wrongParameter(String name, Object value, Class<?> requiredType, Throwable cause) {
        // a repeatable parameter arrives as a list, so the expectation covers one or more values
        boolean many = null != requiredType
                && (List.class.isAssignableFrom(requiredType) || requiredType.isArray());
        // the sent value is quoted back only when there is a single one: a repeated parameter yields
        // the whole raw list here, which reads as noise rather than as the caller's mistake
        String was = value instanceof String sent ? ", but was '" + sent + "'" : "";
        // the window parameters are dates, so their message must not offer a time of day
        boolean date = null != requiredType && LocalDate.class.equals(
                requiredType.isArray() ? requiredType.getComponentType() : requiredType);
        if (cause instanceof DateTimeParseException) {
            String expected = date
                    ? (many ? "one or more ISO-8601 dates" : "an ISO-8601 date")
                    : (many ? "one or more ISO-8601 instants" : "an ISO-8601 instant");
            String example = date ? "2026-11-30" : "2026-11-30T10:00:00Z";
            String qualifier = date ? " with no time of day" : " with an offset";
            return "'" + name + "' must be " + expected + qualifier + ", such as " + example + was;
        }
        // the parts of a date form a date shape but not a day that exists: 2026-02-31 resolves to no
        // instant, and the calendar, not the format, is what refused it. Only a date parameter can
        // fail this way; an instant that parses is either real or a format error above.
        if (cause instanceof DateTimeException) {
            if (date && value instanceof String sent) {
                return "'" + name + "' is not a real date: " + sent + " does not exist" + monthLength(sent);
            }
            return "'" + name + "' has a value this parameter cannot take";
        }
        if (cause instanceof NumberFormatException) {
            return "'" + name + "' must be " + (many ? "whole numbers" : "a whole number") + was;
        }
        return "'" + name + "' has a value this parameter cannot take";
    }

    /** How long the month a date names actually is: the reason a day in it cannot exist. */
    private static String monthLength(String date) {
        if (date.length() < 7) {
            return "";
        }
        try {
            YearMonth month = YearMonth.parse(date.substring(0, 7));
            return " (" + month + " has " + month.lengthOfMonth() + " days)";
        } catch (RuntimeException notAMonth) {
            return "";
        }
    }

    /**
     * Anything the controller itself rejects (400, 409). Already logged where it was raised, so
     * logging again here would report one rejection twice.
     */
    @ExceptionHandler(ResponseStatusException.class)
    ProblemDetail statusException(ResponseStatusException e) {
        return problem(e.getStatusCode(), null == e.getReason() ? "request rejected" : e.getReason());
    }

    /**
     * Stored data this build cannot read: a value that will not map to its column, a metric text the
     * application cannot name. Not a client error. The detail stays generic because the offending value
     * is an internal identifier; it goes to the log, where an operator can act on it.
     */
    @ExceptionHandler(Store.CorruptDataException.class)
    ProblemDetail corruptData(Store.CorruptDataException e) {
        log.error("stored data cannot be read back: {}", e.getMessage());
        return problem(HttpStatus.INTERNAL_SERVER_ERROR, "unreadable-data",
                "the store holds data this service cannot read; "
                + "it must be migrated before a query covering it can answer");
    }

    /**
     * The store could not do what it was asked, and no retry will fix it: a statement the engine rejects,
     * a schema that does not match the code. Deliberately not called corrupt data — the stored rows may be
     * perfect and the defect in the build.
     */
    @ExceptionHandler(Store.FailureException.class)
    ProblemDetail storeFailure(Store.FailureException e) {
        log.error("the store could not complete the request: {}", e.getMessage());
        return problem(HttpStatus.INTERNAL_SERVER_ERROR, "store-failure",
                "the store could not complete the request; the failure is in this service, not in the "
                        + "request, and has been logged");
    }

    /** The store is momentarily unable to answer. The same request, unchanged, may succeed. */
    @ExceptionHandler(Store.TransientException.class)
    ProblemDetail unavailable(Store.TransientException e) {
        log.warn("store temporarily unavailable: {}", e.getMessage());
        return problem(HttpStatus.SERVICE_UNAVAILABLE, "the store is temporarily unable to answer; "
                + "retry the same request");
    }

    /**
     * Anything unplanned. The id ties this response to the stack trace in the log, which is the only
     * way a caller can report a failure whose message does not explain it.
     */
    @ExceptionHandler(Throwable.class)
    ProblemDetail unexpected(Throwable e) {
        String errorId = UUID.randomUUID().toString();
        log.error("unhandled failure, error_id={}", errorId, e);
        ProblemDetail problem = problem(HttpStatus.INTERNAL_SERVER_ERROR,
                "an unexpected failure was recorded; report this error_id with the request");
        problem.setProperty("error_id", errorId);
        return problem;
    }

    /** A problem with its class and retryability already stamped. */
    private static ProblemDetail problem(HttpStatusCode status, String detail) {
        return problem(status, code(status), detail);
    }

    /** The same, under a class narrower than the status: an unknown attribute is a 400, but not one of the value rules. */
    private static ProblemDetail problem(HttpStatusCode status, String code, String detail) {
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(status, detail);
        problem.setType(URI.create(TYPE + code));
        problem.setProperty("retryable", "unavailable".equals(code) || "too-many-requests".equals(code));
        return problem;
    }

    private static void stamp(ProblemDetail problem, HttpStatusCode status) {
        String code = code(status);
        problem.setType(URI.create(TYPE + code));
        problem.setProperty("retryable", "unavailable".equals(code) || "too-many-requests".equals(code));
    }

    /**
     * The class of failure behind a status: the type URI and the retryable flag both derive from it.
     * Package-private so the whole table can be asserted, including the statuses this API does not
     * produce yet.
     */
    static String code(HttpStatusCode status) {
        return switch (status.value()) {
            case 400 -> "invalid-value";
            case 401 -> "unauthenticated";
            case 403 -> "forbidden";
            case 404 -> "not-found";
            case 405 -> "method-not-allowed";
            case 406 -> "not-acceptable";
            case 409 -> "duplicate";
            case 415 -> "unsupported-media-type";
            case 429 -> "too-many-requests";
            case 503 -> "unavailable";
            default -> status.is5xxServerError() ? "unexpected" : "rejected";
        };
    }

    /** The Jackson failure inside the exception Spring wrapped, or null when the body is not JSON. */
    private static JacksonException jacksonFailure(Throwable e) {
        for (Throwable cause = e; null != cause; cause = cause.getCause()) {
            if (cause instanceof JacksonException jackson) {
                return jackson;
            }
        }
        return null;
    }

    /**
     * What a field takes, in the API's words rather than the Java type's. Package-private so the
     * wording of a wrongly typed value can be asserted without a web request.
     */
    static String expected(Class<?> target) {
        if (null == target) {
            return "a value of the declared type";
        }
        if (int.class == target || Integer.class == target || long.class == target || Long.class == target) {
            return "a whole number written as a JSON integer, such as 8";
        }
        if (BigDecimal.class == target || Number.class.isAssignableFrom(target)) {
            return "a number written as a JSON number, such as 12.5";
        }
        if (String.class == target) {
            return "quoted text, such as \"clouds\"";
        }
        if (Instant.class == target) {
            return "ISO-8601 text, such as 2026-11-30T10:00:00Z";
        }
        return "a value of the declared type";
    }

    /** The field a client has to fix: the last named step on the failing path. */
    private static String fieldOf(JacksonException e) {
        String name = null;
        for (JacksonException.Reference reference : e.getPath()) {
            if (null != reference.getPropertyName()) {
                name = reference.getPropertyName();
            }
        }
        return name;
    }

    /**
     * Why the value was refused, in the vocabulary of the type the field expects. Package-private so
     * the wording of a malformed body can be asserted without a web request.
     */
    static String describe(String field, InvalidFormatException wrong) {
        String where = null == field ? "the body" : field;
        Object value = wrong.getValue();
        Class<?> target = wrong.getTargetType();
        if (Instant.class == target) {
            return where + ": '" + value + "' is not an instant; use ISO-8601 with an offset, "
                    + "such as 2026-11-30T10:00:00Z";
        }
        if (BigDecimal.class == target || null != target && Number.class.isAssignableFrom(target)) {
            return where + ": '" + value + "' is not a number";
        }
        if (int.class == target || Integer.class == target) {
            // a float is not a near miss, whole value or not: the field takes a JSON integer
            return where + ": '" + value + "' is not a whole number written as a JSON integer";
        }
        return where + ": '" + value + "' does not fit this field";
    }
}
