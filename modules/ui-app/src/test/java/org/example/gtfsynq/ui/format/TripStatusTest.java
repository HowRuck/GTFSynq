package org.example.gtfsynq.ui.format;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.time.Instant;
import org.example.gtfsynq.ui.data.TripRow;
import org.junit.jupiter.api.Test;

class TripStatusTest {

    private static final Instant NOW = Instant.parse("2026-11-12T10:00:00Z");

    /// A row with the three times the status derives from; the rest is what the status ignores.
    private static TripRow trip(Instant lastSeen, Instant scheduledStart, Instant lastStop) {
        return new TripRow(
                1,
                "feed",
                "trip",
                null,
                "route",
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                lastSeen,
                scheduledStart,
                lastStop);
    }

    @Test
    void tripStartingLaterIsScheduled() {
        var trip = trip(NOW, NOW.plusSeconds(60), null);
        assertEquals(TripStatus.SCHEDULED, TripStatus.of(trip, NOW));
    }

    @Test
    void tripPastItsLastStopIsFinishedEvenWhenStillReported() {
        var trip = trip(NOW, NOW.minusSeconds(3600), NOW.minusSeconds(1));
        assertEquals(TripStatus.FINISHED, TripStatus.of(trip, NOW));
    }

    @Test
    void recentlyReportedTripBeforeItsLastStopIsUnderway() {
        var trip = trip(NOW.minusSeconds(60), NOW.minusSeconds(3600), NOW.plusSeconds(600));
        assertEquals(TripStatus.UNDERWAY, TripStatus.of(trip, NOW));
    }

    @Test
    void unreportedTripBeforeItsLastStopIsStale() {
        var trip = trip(NOW.minus(TripStatus.STALE_AFTER).minusSeconds(1), null, NOW.plusSeconds(600));
        assertEquals(TripStatus.STALE, TripStatus.of(trip, NOW));
    }

    @Test
    void unreportedTripWithoutStopTimesIsStaleNotFinished() {
        var trip = trip(NOW.minusSeconds(3600), null, null);
        assertEquals(TripStatus.STALE, TripStatus.of(trip, NOW));
    }

    @Test
    void recentlyReportedTripWithoutStopTimesIsUnderway() {
        assertEquals(TripStatus.UNDERWAY, TripStatus.of(trip(NOW, null, null), NOW));
    }
}
