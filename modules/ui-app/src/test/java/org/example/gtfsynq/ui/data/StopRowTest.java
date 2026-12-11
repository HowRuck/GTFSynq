package org.example.gtfsynq.ui.data;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Instant;
import org.example.gtfsynq.ui.data.StopRow.StopEvent;
import org.junit.jupiter.api.Test;

/// What a stop row means once the client has mapped it: which time to trust, which id and delay to
/// show, and whether the map can place it. No protobuf, no UI.
class StopRowTest {

    private static final Instant SCHEDULED = Instant.parse("2026-10-30T10:00:00Z");

    @Test
    void usesTheScheduledTimeShiftedByADelayOnlyPrediction() {
        var stop = stop(new StopEvent(null, SCHEDULED, 600));

        assertEquals(SCHEDULED.plusSeconds(600), stop.bestTime(), "a feed that only sends a delay still orders stops");
    }

    @Test
    void prefersTheLivePredictionOverTheSchedule() {
        var live = Instant.parse("2026-10-30T10:02:00Z");
        var stop = stop(new StopEvent(live, SCHEDULED, 600));

        assertEquals(live, stop.bestTime());
    }

    @Test
    void fallsBackToTheDepartureWhenTheArrivalSaysNothing() {
        var departure = Instant.parse("2026-10-30T10:01:00Z");

        var stop = new StopRow(
                1,
                "A",
                null,
                null,
                new StopEvent(null, null, null),
                new StopEvent(departure, SCHEDULED, null),
                true,
                false,
                null,
                null);

        assertEquals(departure, stop.bestTime(), "a departure prediction counts when the arrival has none");
    }

    @Test
    void leavesAStopWithoutAnyTimeUnclassified() {
        var stop = new StopRow(
                1,
                "A",
                null,
                null,
                new StopEvent(null, null, null),
                new StopEvent(null, null, null),
                true,
                false,
                null,
                null);

        assertNull(stop.bestTime(), "a stop the feed never timed has no position in the trip");
    }

    @Test
    void namesTheStopByItsScheduleIdAndFallsBackToTheAssignedOne() {
        assertEquals(
                "scheduled-id",
                new StopRow(1, "scheduled-id", "assigned-id", null, NONE, NONE, true, false, null, null).id());
        assertEquals(
                "assigned-id", new StopRow(1, null, "assigned-id", null, NONE, NONE, true, false, null, null).id());
    }

    @Test
    void reportsTheArrivalDelayBeforeTheDepartureOne() {
        var both = new StopRow(
                1,
                "A",
                null,
                null,
                new StopEvent(null, SCHEDULED, 60),
                new StopEvent(null, SCHEDULED, 120),
                true,
                false,
                null,
                null);
        var departureOnly =
                new StopRow(1, "A", null, null, NONE, new StopEvent(null, SCHEDULED, 120), true, false, null, null);

        assertEquals(60, both.delay());
        assertEquals(120, departureOnly.delay());
        assertNull(new StopRow(1, "A", null, null, NONE, NONE, true, false, null, null).delay());
    }

    @Test
    void placesTheStopOnTheMapOnlyWithBothCoordinates() {
        assertTrue(new StopRow(1, "A", null, null, NONE, NONE, true, false, 52.5, 13.4).hasPosition());
        assertFalse(
                new StopRow(1, "A", null, null, NONE, NONE, true, false, 52.5, null).hasPosition(),
                "a latitude alone cannot be drawn");
    }

    private static final StopEvent NONE = new StopEvent(null, null, null);

    private static StopRow stop(StopEvent arrival) {
        return new StopRow(1, "A", null, null, arrival, NONE, true, false, null, null);
    }
}
