package org.example.gtfsynq.ui.data;

import static org.assertj.core.api.Assertions.*;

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

        assertThat(stop.bestTime())
                .as("a feed that only sends a delay still orders stops")
                .isEqualTo(SCHEDULED.plusSeconds(600));
    }

    @Test
    void prefersTheLivePredictionOverTheSchedule() {
        var live = Instant.parse("2026-10-30T10:02:00Z");
        var stop = stop(new StopEvent(live, SCHEDULED, 600));

        assertThat(stop.bestTime()).isEqualTo(live);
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

        assertThat(stop.bestTime())
                .as("a departure prediction counts when the arrival has none")
                .isEqualTo(departure);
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

        assertThat(stop.bestTime())
                .as("a stop the feed never timed has no position in the trip")
                .isNull();
    }

    @Test
    void namesTheStopByItsScheduleIdAndFallsBackToTheAssignedOne() {
        assertThat(new StopRow(1, "scheduled-id", "assigned-id", null, NONE, NONE, true, false, null, null).id())
                .isEqualTo("scheduled-id");
        assertThat(new StopRow(1, null, "assigned-id", null, NONE, NONE, true, false, null, null).id())
                .isEqualTo("assigned-id");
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

        assertThat(both.delay()).isEqualTo(60);
        assertThat(departureOnly.delay()).isEqualTo(120);
        assertThat(new StopRow(1, "A", null, null, NONE, NONE, true, false, null, null).delay())
                .isNull();
    }

    @Test
    void placesTheStopOnTheMapOnlyWithBothCoordinates() {
        assertThat(new StopRow(1, "A", null, null, NONE, NONE, true, false, 52.5, 13.4).hasPosition())
                .isTrue();
        assertThat(new StopRow(1, "A", null, null, NONE, NONE, true, false, 52.5, null).hasPosition())
                .as("a latitude alone cannot be drawn")
                .isFalse();
    }

    private static final StopEvent NONE = new StopEvent(null, null, null);

    private static StopRow stop(StopEvent arrival) {
        return new StopRow(1, "A", null, null, arrival, NONE, true, false, null, null);
    }
}
