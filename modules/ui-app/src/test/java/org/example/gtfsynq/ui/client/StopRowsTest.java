package org.example.gtfsynq.ui.client;

import static org.assertj.core.api.Assertions.*;

import com.google.protobuf.Timestamp;
import java.time.Instant;
import org.example.gtfsynq.shared.protocol.query.StopTimeUpdate;
import org.junit.jupiter.api.Test;

/// The one place a stop time update's schema is read: every presence flag must become a `null`
/// rather than a protobuf default, or a stop the feed never timed would be drawn at 1970 and a stop
/// without coordinates would be placed in the Gulf of Guinea.
class StopRowsTest {

    @Test
    void mapsEveryFieldOfAFullMessage() {
        var message = StopTimeUpdate.newBuilder()
                .setTripUpdateId(7)
                .setStopSequence(3)
                .setStopId("stop-id")
                .setStopName("Central Station")
                .setArrivalTime(at("2026-10-30T10:02:00Z"))
                .setScheduledArrivalTime(at("2026-10-30T10:00:00Z"))
                .setArrivalDelay(120)
                .setDepartureTime(at("2026-10-30T10:03:00Z"))
                .setScheduledDepartureTime(at("2026-10-30T10:01:00Z"))
                .setDepartureDelay(180)
                .setScheduleRelationship("SKIPPED")
                .setRealtime(true)
                .setStopLat(52.5)
                .setStopLon(13.4)
                .build();

        var row = StopRows.of(message);

        assertThat(row.sequence()).isEqualTo(3);
        assertThat(row.stopId()).isEqualTo("stop-id");
        assertThat(row.stopName()).isEqualTo("Central Station");
        assertThat(row.arrival().predicted()).isEqualTo(Instant.parse("2026-10-30T10:02:00Z"));
        assertThat(row.arrival().scheduled()).isEqualTo(Instant.parse("2026-10-30T10:00:00Z"));
        assertThat(row.arrival().delay()).isEqualTo(120);
        assertThat(row.departure().predicted()).isEqualTo(Instant.parse("2026-10-30T10:03:00Z"));
        assertThat(row.departure().delay()).isEqualTo(180);
        assertThat(row.realtime()).isTrue();
        assertThat(row.skipped()).as("the feed's SKIPPED is the row's own flag").isTrue();
        assertThat(row.latitude()).isEqualTo(52.5);
        assertThat(row.longitude()).isEqualTo(13.4);
        assertThat(row.hasPosition()).isTrue();
    }

    @Test
    void mapsAnEmptyMessageToAbsentValues() {
        var row = StopRows.of(StopTimeUpdate.getDefaultInstance());

        assertThat(row.sequence()).isEqualTo(0);
        assertThat(row.stopId()).isNull();
        assertThat(row.stopName()).isNull();
        assertThat(row.id()).as("a row without either id names no stop").isNull();
        assertThat(row.arrival().predicted()).isNull();
        assertThat(row.arrival().delay()).as("an unset delay is not on time").isNull();
        assertThat(row.departure().scheduled()).isNull();
        assertThat(row.delay()).isNull();
        assertThat(row.bestTime()).isNull();
        assertThat(row.realtime()).isFalse();
        assertThat(row.skipped()).isFalse();
        assertThat(row.latitude()).isNull();
        assertThat(row.longitude()).isNull();
        assertThat(row.hasPosition())
                .as("an absent coordinate is not zero degrees")
                .isFalse();
    }

    @Test
    void treatsAnEpochZeroTimestampAsAbsent() {
        var row = StopRows.of(StopTimeUpdate.newBuilder()
                .setScheduledArrivalTime(Timestamp.getDefaultInstance())
                .build());

        assertThat(row.arrival().scheduled())
                .as("1970-01-01 is a protobuf default, not a schedule")
                .isNull();
        assertThat(row.bestTime()).isNull();
    }

    @Test
    void keepsTheStopTheFeedAssignedWhenTheScheduleHasNoId() {
        var row = StopRows.of(
                StopTimeUpdate.newBuilder().setAssignedStopId("assigned-id").build());

        assertThat(row.id())
                .as("an added stop is named by the id the feed gave it")
                .isEqualTo("assigned-id");
    }

    private static Timestamp at(String instant) {
        return Timestamp.newBuilder()
                .setSeconds(Instant.parse(instant).getEpochSecond())
                .build();
    }
}
