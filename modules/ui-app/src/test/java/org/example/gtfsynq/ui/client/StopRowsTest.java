package org.example.gtfsynq.ui.client;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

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

        assertEquals(3, row.sequence());
        assertEquals("stop-id", row.stopId());
        assertEquals("Central Station", row.stopName());
        assertEquals(Instant.parse("2026-10-30T10:02:00Z"), row.arrival().predicted());
        assertEquals(Instant.parse("2026-10-30T10:00:00Z"), row.arrival().scheduled());
        assertEquals(120, row.arrival().delay());
        assertEquals(Instant.parse("2026-10-30T10:03:00Z"), row.departure().predicted());
        assertEquals(180, row.departure().delay());
        assertTrue(row.realtime());
        assertTrue(row.skipped(), "the feed's SKIPPED is the row's own flag");
        assertEquals(52.5, row.latitude());
        assertEquals(13.4, row.longitude());
        assertTrue(row.hasPosition());
    }

    @Test
    void mapsAnEmptyMessageToAbsentValues() {
        var row = StopRows.of(StopTimeUpdate.getDefaultInstance());

        assertEquals(0, row.sequence());
        assertNull(row.stopId());
        assertNull(row.stopName());
        assertNull(row.id(), "a row without either id names no stop");
        assertNull(row.arrival().predicted());
        assertNull(row.arrival().delay(), "an unset delay is not on time");
        assertNull(row.departure().scheduled());
        assertNull(row.delay());
        assertNull(row.bestTime());
        assertFalse(row.realtime());
        assertFalse(row.skipped());
        assertNull(row.latitude());
        assertNull(row.longitude());
        assertFalse(row.hasPosition(), "an absent coordinate is not zero degrees");
    }

    @Test
    void treatsAnEpochZeroTimestampAsAbsent() {
        var row = StopRows.of(StopTimeUpdate.newBuilder()
                .setScheduledArrivalTime(Timestamp.getDefaultInstance())
                .build());

        assertNull(row.arrival().scheduled(), "1970-01-01 is a protobuf default, not a schedule");
        assertNull(row.bestTime());
    }

    @Test
    void keepsTheStopTheFeedAssignedWhenTheScheduleHasNoId() {
        var row = StopRows.of(
                StopTimeUpdate.newBuilder().setAssignedStopId("assigned-id").build());

        assertEquals("assigned-id", row.id(), "an added stop is named by the id the feed gave it");
    }

    private static Timestamp at(String instant) {
        return Timestamp.newBuilder()
                .setSeconds(Instant.parse(instant).getEpochSecond())
                .build();
    }
}
