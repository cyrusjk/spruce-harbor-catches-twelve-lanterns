package com.genesys.challenge.api;

import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.DateTimeException;
import java.time.Instant;
import java.time.LocalDate;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * The words a value of the wrong JSON type is refused with, asserted without a web request: the mapping
 * from a declared type to what the caller has to send.
 */
class RequestErrorHandlerTests {

    private static final String WHOLE = "a whole number written as a JSON integer, such as 8";
    private static final String NUMBER = "a number written as a JSON number, such as 12.5";

    @Test
    void namesAWholeNumber() {
        assertEquals(WHOLE, RequestErrorHandler.expected(int.class));
        assertEquals(WHOLE, RequestErrorHandler.expected(Integer.class));
        assertEquals(WHOLE, RequestErrorHandler.expected(long.class));
        assertEquals(WHOLE, RequestErrorHandler.expected(Long.class));
    }

    @Test
    void namesANumber() {
        assertEquals(NUMBER, RequestErrorHandler.expected(BigDecimal.class));
        // a floating-point target is a number too, not a whole number
        assertEquals(NUMBER, RequestErrorHandler.expected(Double.class));
    }

    @Test
    void namesTextAndInstants() {
        assertEquals("quoted text, such as \"clouds\"", RequestErrorHandler.expected(String.class));
        assertEquals("ISO-8601 text, such as 2026-11-30T10:00:00Z", RequestErrorHandler.expected(Instant.class));
    }

    @Test
    void fallsBackToTheDeclaredType() {
        assertEquals("a value of the declared type", RequestErrorHandler.expected(null));
        assertEquals("a value of the declared type", RequestErrorHandler.expected(Object.class));
    }

    @Test
    void saysWhyADateDoesNotExist() {
        // the format was fine; the calendar is what refused it, so the month and its length are the answer
        assertEquals("'from' is not a real date: 2026-02-31 does not exist (2026-02 has 28 days)",
                RequestErrorHandler.wrongParameter("from", "2026-02-31", LocalDate.class,
                        new DateTimeException("Invalid date 'FEBRUARY 31'")));
        // a leap year is not special-cased: February is measured, not assumed
        assertEquals("'from' is not a real date: 2024-02-30 does not exist (2024-02 has 29 days)",
                RequestErrorHandler.wrongParameter("from", "2024-02-30", LocalDate.class,
                        new DateTimeException("Invalid date 'FEBRUARY 30'")));
        // a value with no month to measure gets the fact alone, never a guess at the month
        assertEquals("'from' is not a real date: x does not exist",
                RequestErrorHandler.wrongParameter("from", "x", LocalDate.class,
                        new DateTimeException("bad")));
        assertEquals("'from' is not a real date: 2026-xx-31 does not exist",
                RequestErrorHandler.wrongParameter("from", "2026-xx-31", LocalDate.class,
                        new DateTimeException("bad")));
        // exactly seven characters is a month with no day: still measurable
        assertEquals("'from' is not a real date: 2026-02 does not exist (2026-02 has 28 days)",
                RequestErrorHandler.wrongParameter("from", "2026-02", LocalDate.class,
                        new DateTimeException("bad")));
    }

    @Test
    void keepsTheGenericWordingForANonDate() {
        // only from and to are dates; an instant that fails this way has no month to name
        assertEquals("'at' has a value this parameter cannot take",
                RequestErrorHandler.wrongParameter("at", "x", Instant.class, new DateTimeException("bad")));
    }
}
