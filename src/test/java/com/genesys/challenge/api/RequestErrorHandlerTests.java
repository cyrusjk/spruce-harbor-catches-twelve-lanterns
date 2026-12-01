package com.genesys.challenge.api;

import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.Instant;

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
}
