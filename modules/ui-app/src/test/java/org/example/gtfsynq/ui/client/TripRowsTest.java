package org.example.gtfsynq.ui.client;

import static org.assertj.core.api.Assertions.*;

import com.google.protobuf.Timestamp;
import java.time.Instant;
import org.example.gtfsynq.shared.protocol.query.TripUpdate;
import org.junit.jupiter.api.Test;

/// The one place the schema is read: every presence flag must become a `null` rather than a
/// protobuf default, or the console would show `0.0.0` times and zero-second delays that the feed
/// never sent.
class TripRowsTest {

    @Test
    void mapsEveryFieldOfAFullMessage() {
        var message = TripUpdate.newBuilder()
                .setTripUpdateId(42)
                .setFeedId("feed")
                .setTripId("trip")
                .setTripShortName("Trip 1")
                .setRouteId("route")
                .setRouteShortName("10")
                .setRouteLongName("Central - North")
                .setAgencyName("VOS")
                .setRouteType(3)
                .setStartDate("2026-10-23")
                .setStartTime("23:15:00")
                .setCurrentDelay(120)
                .setLastSeenAt(at("2026-10-23T23:20:00Z"))
                .setScheduledStartAt(at("2026-10-23T23:15:00Z"))
                .setLastStopAt(at("2026-10-24T00:10:00Z"))
                .build();

        var row = TripRows.of(message);

        assertThat(row.tripUpdateId()).isEqualTo(42);
        assertThat(row.feedId()).isEqualTo("feed");
        assertThat(row.tripName()).isEqualTo("Trip 1");
        assertThat(row.routeName()).isEqualTo("Central - North");
        assertThat(row.agencyName()).isEqualTo("VOS");
        assertThat(row.routeType()).isEqualTo(3);
        assertThat(row.startDate()).isEqualTo("2026-10-23");
        assertThat(row.startTime()).isEqualTo("23:15:00");
        assertThat(row.currentDelay()).isEqualTo(120);
        assertThat(row.lastSeenAt()).isEqualTo(Instant.parse("2026-10-23T23:20:00Z"));
        assertThat(row.scheduledStartAt()).isEqualTo(Instant.parse("2026-10-23T23:15:00Z"));
        assertThat(row.lastStopAt()).isEqualTo(Instant.parse("2026-10-24T00:10:00Z"));
    }

    @Test
    void mapsAnEmptyMessageToAbsentValues() {
        var row = TripRows.of(TripUpdate.getDefaultInstance());

        assertThat(row.feedId())
                .as("the feed id is a plain string, never absent")
                .isEqualTo("");
        assertThat(row.tripId()).isNull();
        assertThat(row.tripShortName()).isNull();
        assertThat(row.routeId()).isNull();
        assertThat(row.agencyName()).isNull();
        assertThat(row.routeType())
                .as("an unset route type is not route type zero")
                .isNull();
        assertThat(row.startDate()).isNull();
        assertThat(row.startTime()).isNull();
        assertThat(row.currentDelay()).as("an unset delay is not on time").isNull();
        assertThat(row.lastSeenAt()).isNull();
        assertThat(row.scheduledStartAt()).isNull();
        assertThat(row.lastStopAt()).isNull();
    }

    @Test
    void treatsAnEpochZeroTimestampAsAbsent() {
        var row = TripRows.of(TripUpdate.newBuilder()
                .setLastSeenAt(Timestamp.getDefaultInstance())
                .build());

        assertThat(row.lastSeenAt())
                .as("1970-01-01 is a protobuf default, not a sighting")
                .isNull();
    }

    private static Timestamp at(String instant) {
        return Timestamp.newBuilder()
                .setSeconds(Instant.parse(instant).getEpochSecond())
                .build();
    }
}
