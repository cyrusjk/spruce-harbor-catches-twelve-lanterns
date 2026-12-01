package com.genesys.challenge.api;

import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import java.time.Instant;
import java.time.LocalDate;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * The window a query gets, as pure functions: the day the latest-data case resolves to, and the day
 * arithmetic and limits of a requested range. No context, no store.
 */
class MeasurementControllerTests {

    private static final Instant NOW = Instant.parse("2026-12-01T12:00:00Z");
    private static final Instant LATEST = Instant.parse("2026-11-30T06:00:00Z");
    private static final LocalDate TODAY = LocalDate.parse("2026-12-01");

    @Test
    void latestDataIsTheDayOfTheNewestReading() {
        MeasurementController.Window window = MeasurementController.dayOf(LATEST, NOW);

        assertEquals(LocalDate.parse("2026-11-30"), window.from());
        assertEquals(LocalDate.parse("2026-11-30"), window.to());
        assertEquals(Instant.parse("2026-11-30T00:00:00Z"), window.start());
        // exclusive of the next midnight, so the whole of the 30th is covered
        assertEquals(Instant.parse("2026-12-01T00:00:00Z"), window.end());
    }

    @Test
    void latestDataIsTodayWhenNothingIsStored() {
        MeasurementController.Window window = MeasurementController.dayOf(null, NOW);

        assertEquals(TODAY, window.from());
        assertEquals(TODAY, window.to());
    }

    @Test
    void rejectsAStartWithoutAnEnd() {
        // the brief defines a window by both dates or by neither: one date alone has no defined end
        ResponseStatusException rejection = assertThrows(ResponseStatusException.class,
                () -> MeasurementController.requireBothOrNeither(TODAY.minusDays(3), null));

        assertEquals(HttpStatus.BAD_REQUEST, rejection.getStatusCode());
        assertEquals("'from' was sent without 'to': the window has no defined end. Send both dates, "
                + "or neither for the latest data.", rejection.getReason());
    }

    @Test
    void rejectsAnEndWithoutAStart() {
        ResponseStatusException rejection = assertThrows(ResponseStatusException.class,
                () -> MeasurementController.requireBothOrNeither(null, TODAY));

        assertEquals(HttpStatus.BAD_REQUEST, rejection.getStatusCode());
        assertEquals("'to' was sent without 'from': the window has no defined start. Send both dates, "
                + "or neither for the latest data.", rejection.getReason());
    }

    @Test
    void keepsBothDatesWhenBothAreGiven() {
        LocalDate from = LocalDate.parse("2026-11-01");
        LocalDate to = LocalDate.parse("2026-11-30");

        MeasurementController.Window window = MeasurementController.window(from, to);

        assertEquals(from, window.from());
        assertEquals(to, window.to());
        assertEquals(Instant.parse("2026-11-01T00:00:00Z"), window.start());
        assertEquals(Instant.parse("2026-12-01T00:00:00Z"), window.end());
    }

    @Test
    void coversTheLastMillisecondOfTheEndDay() {
        MeasurementController.Window window = MeasurementController.window(TODAY, TODAY);

        assertEquals(Instant.parse("2026-12-01T23:59:59.999Z"), window.end().minusMillis(1));
        assertEquals(Instant.parse("2026-12-02T00:00:00Z"), window.end());
    }

    @Test
    void acceptsOneDay() {
        MeasurementController.Window window = MeasurementController.window(TODAY, TODAY);

        assertEquals(TODAY, window.from());
        assertEquals(TODAY, window.to());
    }

    @Test
    void acceptsThirtyDays() {
        LocalDate from = TODAY.minusDays(29);

        MeasurementController.Window window = MeasurementController.window(from, TODAY);

        assertEquals(from, window.from());
    }

    @Test
    void rejectsThirtyOneDays() {
        ResponseStatusException rejection = assertThrows(ResponseStatusException.class,
                () -> MeasurementController.window(TODAY.minusDays(30), TODAY));

        assertEquals(HttpStatus.BAD_REQUEST, rejection.getStatusCode());
        assertEquals("the date window must span between 1 and 30 days, but covered 31",
                rejection.getReason());
    }

    @Test
    void rejectsAnEndBeforeTheStart() {
        ResponseStatusException rejection = assertThrows(ResponseStatusException.class,
                () -> MeasurementController.window(TODAY, TODAY.minusDays(1)));

        assertEquals(HttpStatus.BAD_REQUEST, rejection.getStatusCode());
        assertEquals("to must be on or after from", rejection.getReason());
    }

    @Test
    void rejectsAWindowBeforeTheEpoch() {
        ResponseStatusException rejection = assertThrows(ResponseStatusException.class,
                () -> MeasurementController.window(LocalDate.parse("1969-12-31"),
                        LocalDate.parse("1970-01-01")));

        assertEquals(HttpStatus.BAD_REQUEST, rejection.getStatusCode());
        assertEquals("the date window must start on or after 1970-01-01", rejection.getReason());
    }

    @Test
    void acceptsTheEpochItself() {
        MeasurementController.Window window = MeasurementController.window(
                LocalDate.parse("1970-01-01"), LocalDate.parse("1970-01-01"));

        assertEquals(Instant.EPOCH, window.start());
    }
}
