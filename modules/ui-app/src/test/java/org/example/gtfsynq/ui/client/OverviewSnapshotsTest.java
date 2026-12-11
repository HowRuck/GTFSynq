package org.example.gtfsynq.ui.client;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import com.google.protobuf.Timestamp;
import java.time.Instant;
import org.example.gtfsynq.shared.protocol.query.FeedHealthCounts;
import org.example.gtfsynq.shared.protocol.query.OverviewReply;
import org.junit.jupiter.api.Test;

/// The overview reply is read in one place, so its two traps are pinned here: the realtime feed
/// count is the sum of the health buckets rather than a field, and an absent update time must stay
/// absent instead of becoming 1970.
class OverviewSnapshotsTest {

    private static final Instant POLLED_AT = Instant.parse("2026-11-12T10:00:00Z");

    @Test
    void mapsTheCountsAndAddsUpTheRealtimeFeeds() {
        var reply = OverviewReply.newBuilder()
                .setStaticFeeds(4)
                .setRoutes(120)
                .setStops(800)
                .setTrips(3_000)
                .setLiveTripUpdates(1_200_000)
                .setLiveStopTimeUpdates(4_800_000)
                .setStaticHealth(health(4, 0, 0, 0))
                .setRealtimeHealth(health(5, 1, 0, 2))
                .setLastTripUpdateAt(Timestamp.newBuilder()
                        .setSeconds(POLLED_AT.minusSeconds(30).getEpochSecond()))
                .build();

        var snapshot = OverviewSnapshots.of(reply, POLLED_AT);

        assertEquals(4, snapshot.staticFeeds());
        assertEquals(8, snapshot.realtimeFeeds(), "the realtime feeds are the health buckets added up");
        assertEquals(120, snapshot.routes());
        assertEquals(800, snapshot.stops());
        assertEquals(3_000, snapshot.trips());
        assertEquals(1_200_000, snapshot.liveTripUpdates());
        assertEquals(4_800_000, snapshot.liveStopTimeUpdates());
        assertEquals(
                new org.example.gtfsynq.ui.data.OverviewSnapshot.FeedHealth(5, 1, 0, 2), snapshot.realtimeHealth());
        assertEquals(POLLED_AT.minusSeconds(30), snapshot.lastTripUpdateAt());
        assertEquals(POLLED_AT, snapshot.polledAt());
    }

    @Test
    void keepsAnAbsentUpdateTimeAbsent() {
        var snapshot = OverviewSnapshots.of(OverviewReply.getDefaultInstance(), POLLED_AT);

        assertNull(snapshot.lastTripUpdateAt(), "the backend never saw a trip update");
        assertEquals(0, snapshot.realtimeFeeds());
    }

    @Test
    void treatsAnEpochZeroUpdateTimeAsAbsent() {
        var snapshot = OverviewSnapshots.of(
                OverviewReply.newBuilder()
                        .setLastTripUpdateAt(Timestamp.getDefaultInstance())
                        .build(),
                POLLED_AT);

        assertNull(snapshot.lastTripUpdateAt(), "1970-01-01 is a protobuf default, not a sighting");
    }

    private static FeedHealthCounts health(long healthy, long warning, long error, long unknown) {
        return FeedHealthCounts.newBuilder()
                .setHealthy(healthy)
                .setWarning(warning)
                .setError(error)
                .setUnknown(unknown)
                .build();
    }
}
