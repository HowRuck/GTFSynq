package org.example.gtfsynq.ui.client;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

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

        assertEquals(42, row.tripUpdateId());
        assertEquals("feed", row.feedId());
        assertEquals("Trip 1", row.tripName());
        assertEquals("Central - North", row.routeName());
        assertEquals("VOS", row.agencyName());
        assertEquals(3, row.routeType());
        assertEquals("2026-10-23", row.startDate());
        assertEquals("23:15:00", row.startTime());
        assertEquals(120, row.currentDelay());
        assertEquals(Instant.parse("2026-10-23T23:20:00Z"), row.lastSeenAt());
        assertEquals(Instant.parse("2026-10-23T23:15:00Z"), row.scheduledStartAt());
        assertEquals(Instant.parse("2026-10-24T00:10:00Z"), row.lastStopAt());
    }

    @Test
    void mapsAnEmptyMessageToAbsentValues() {
        var row = TripRows.of(TripUpdate.getDefaultInstance());

        assertEquals("", row.feedId(), "the feed id is a plain string, never absent");
        assertNull(row.tripId());
        assertNull(row.tripShortName());
        assertNull(row.routeId());
        assertNull(row.agencyName());
        assertNull(row.routeType(), "an unset route type is not route type zero");
        assertNull(row.startDate());
        assertNull(row.startTime());
        assertNull(row.currentDelay(), "an unset delay is not on time");
        assertNull(row.lastSeenAt());
        assertNull(row.scheduledStartAt());
        assertNull(row.lastStopAt());
    }

    @Test
    void treatsAnEpochZeroTimestampAsAbsent() {
        var row = TripRows.of(TripUpdate.newBuilder()
                .setLastSeenAt(Timestamp.getDefaultInstance())
                .build());

        assertNull(row.lastSeenAt(), "1970-01-01 is a protobuf default, not a sighting");
    }

    private static Timestamp at(String instant) {
        return Timestamp.newBuilder()
                .setSeconds(Instant.parse(instant).getEpochSecond())
                .build();
    }
}
