package org.example.gtfsynq.ui.data;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.time.Instant;
import org.junit.jupiter.api.Test;

class OverviewSnapshotTest {

    private static final Instant POLLED_AT = Instant.parse("2026-11-12T10:00:00Z");

    @Test
    void agesTheNewestTripUpdateAgainstTheMomentTheSnapshotWasRead() {
        var snapshot = snapshot(POLLED_AT.minusSeconds(90));

        assertEquals(Duration.ofSeconds(90), snapshot.tripUpdateAge().orElseThrow());
    }

    @Test
    void hasNoAgeWhenTheBackendNeverSawATripUpdate() {
        assertTrue(snapshot(null).tripUpdateAge().isEmpty());
    }

    @Test
    void countsTheFeedsInEveryHealthBucket() {
        assertEquals(16, new OverviewSnapshot.FeedHealth(12, 1, 2, 1).total());
        assertEquals(0, OverviewSnapshot.FeedHealth.NONE.total());
    }

    @Test
    void treatsMissingHealthAsAnEmptyBucket() {
        var snapshot = new OverviewSnapshot(0, 0, 0, 0, 0, 0, 0, null, null, null, POLLED_AT);

        assertEquals(OverviewSnapshot.FeedHealth.NONE, snapshot.staticHealth());
        assertEquals(OverviewSnapshot.FeedHealth.NONE, snapshot.realtimeHealth());
    }

    private static OverviewSnapshot snapshot(Instant lastTripUpdateAt) {
        return new OverviewSnapshot(
                4,
                6,
                120,
                800,
                3_000,
                1_200_000,
                4_800_000,
                new OverviewSnapshot.FeedHealth(4, 0, 0, 0),
                new OverviewSnapshot.FeedHealth(5, 1, 0, 0),
                lastTripUpdateAt,
                POLLED_AT);
    }
}
