package org.example.gtfsynq.shared.model.dto;

import static org.assertj.core.api.Assertions.*;

import com.google.transit.realtime.GtfsRealtime.TripUpdate.StopTimeEvent;
import com.google.transit.realtime.GtfsRealtime.TripUpdate.StopTimeUpdate;
import java.time.Instant;
import org.junit.jupiter.api.Test;

/// Covers what the deduplication hash considers a change: a delay when the feed publishes one, and
/// otherwise the minute of the predicted time, so a time-only feed (HSL) is not treated as frozen.
class TripStopTimeUpdateDtoTest {

    private static final long TRIP_KEY = 42L;

    private static final String FEED = "helsinki-hsl";

    private static final Instant FEED_TS = Instant.parse("2026-11-01T12:00:00Z");

    @Test
    void aTimeOnlyPredictionIsUnchangedWithinTheSameMinute() {
        assertThat(hashOf("2026-11-01T12:00:50Z", null)).isEqualTo(hashOf("2026-11-01T12:00:10Z", null));
    }

    @Test
    void aTimeOnlyPredictionChangesWhenItMovesToAnotherMinute() {
        assertThat(hashOf("2026-11-01T12:02:10Z", null)).isNotEqualTo(hashOf("2026-11-01T12:00:10Z", null));
    }

    @Test
    void aPublishedDelayKeepsTheTimeOutOfTheHash() {
        assertThat(hashOf("2026-11-01T13:30:10Z", 120)).isEqualTo(hashOf("2026-11-01T12:00:10Z", 120));
    }

    @Test
    void delaysAreComparedOutsideTheHash() {
        assertThat(hashOf("2026-11-01T12:00:10Z", 300))
                .as("the hash leaves delays out on purpose; the sink compares them separately")
                .isEqualTo(hashOf("2026-11-01T12:00:10Z", 120));
    }

    @Test
    void aMissingTimeAndDelayLeavesTheHashAlone() {
        assertThat(hashOf(null, null)).isEqualTo(hashOf(null, null));
    }

    @Test
    void derivedValuesDoNotChangeTheHash() {
        var row = update(Instant.parse("2026-11-01T12:00:10Z"), null);

        var withEffective = row.withEffectiveValues(
                180, Instant.parse("2026-11-01T12:03:10Z"), Instant.parse("2026-11-01T12:03:40Z"), 180, 150);

        assertThat(withEffective.hash())
                .as("the hash describes what the producer sent")
                .isEqualTo(row.hash());
    }

    @Test
    void namingAStopDescribesTheStoredRow() {
        var row = update(Instant.parse("2026-11-01T12:00:10Z"), null);

        assertThat(row.withStopId("2413601"))
                .as("an unchanged stop id returns the same instance")
                .isSameAs(row);

        var named = row.withStopId("2411601");

        assertThat(named.stopId()).isEqualTo("2411601");
        assertThat(named.hash()).as("the stop id is part of the stored row").isNotEqualTo(row.hash());
        assertThat(update(Instant.parse("2026-11-01T12:00:10Z"), null)
                        .withStopId("2411601")
                        .hash())
                .as("the same row must hash the same regardless of which instance named it")
                .isEqualTo(named.hash());
    }

    @Test
    void resolvingASequenceDescribesTheStoredRow() {
        var resolved = update(Instant.parse("2026-11-01T12:00:10Z"), null).withStopSequence(7);

        assertThat(resolved.stopSequence()).isEqualTo(7);
        assertThat(resolved.hash())
                .as("the same row must hash the same regardless of which instance resolved it")
                .isEqualTo(update(Instant.parse("2026-11-01T12:00:10Z"), null)
                        .withStopSequence(7)
                        .hash());
        assertThat(update(Instant.parse("2026-11-01T12:00:10Z"), null)
                        .withStopSequence(8)
                        .hash())
                .as("the sequence is part of the stored row")
                .isNotEqualTo(resolved.hash());
    }

    private static long hashOf(String arrival, Integer delay) {
        return update(arrival == null ? null : Instant.parse(arrival), delay).hash();
    }

    private static TripStopTimeUpdateDto update(Instant arrival, Integer delay) {
        var event = StopTimeEvent.newBuilder();
        if (arrival != null) {
            event.setTime(arrival.getEpochSecond());
        }
        if (delay != null) {
            event.setDelay(delay);
        }
        var stopTimeUpdate = StopTimeUpdate.newBuilder()
                .setStopId("2413601")
                .setArrival(event)
                .build();
        return TripStopTimeUpdateDto.fromProto(TRIP_KEY, FEED, FEED_TS, stopTimeUpdate);
    }
}
