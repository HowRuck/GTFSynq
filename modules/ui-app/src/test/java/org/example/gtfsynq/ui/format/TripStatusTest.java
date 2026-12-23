package org.example.gtfsynq.ui.format;

import static org.assertj.core.api.Assertions.*;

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
        assertThat(TripStatus.of(trip, NOW)).isEqualTo(TripStatus.SCHEDULED);
    }

    @Test
    void tripPastItsLastStopIsFinishedEvenWhenStillReported() {
        var trip = trip(NOW, NOW.minusSeconds(3600), NOW.minusSeconds(1));
        assertThat(TripStatus.of(trip, NOW)).isEqualTo(TripStatus.FINISHED);
    }

    @Test
    void recentlyReportedTripBeforeItsLastStopIsUnderway() {
        var trip = trip(NOW.minusSeconds(60), NOW.minusSeconds(3600), NOW.plusSeconds(600));
        assertThat(TripStatus.of(trip, NOW)).isEqualTo(TripStatus.UNDERWAY);
    }

    @Test
    void unreportedTripBeforeItsLastStopIsStale() {
        var trip = trip(NOW.minus(TripStatus.STALE_AFTER).minusSeconds(1), null, NOW.plusSeconds(600));
        assertThat(TripStatus.of(trip, NOW)).isEqualTo(TripStatus.STALE);
    }

    @Test
    void unreportedTripWithoutStopTimesIsStaleNotFinished() {
        var trip = trip(NOW.minusSeconds(3600), null, null);
        assertThat(TripStatus.of(trip, NOW)).isEqualTo(TripStatus.STALE);
    }

    @Test
    void recentlyReportedTripWithoutStopTimesIsUnderway() {
        assertThat(TripStatus.of(trip(NOW, null, null), NOW)).isEqualTo(TripStatus.UNDERWAY);
    }
}
