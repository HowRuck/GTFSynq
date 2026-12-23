package org.example.gtfsynq.ui.data;

import static org.assertj.core.api.Assertions.*;

import java.time.Duration;
import java.time.Instant;
import org.junit.jupiter.api.Test;

class OverviewSnapshotTest {

    private static final Instant POLLED_AT = Instant.parse("2026-11-12T10:00:00Z");

    @Test
    void agesTheNewestTripUpdateAgainstTheMomentTheSnapshotWasRead() {
        var snapshot = snapshot(POLLED_AT.minusSeconds(90));

        assertThat(snapshot.tripUpdateAge().orElseThrow()).isEqualTo(Duration.ofSeconds(90));
    }

    @Test
    void hasNoAgeWhenTheBackendNeverSawATripUpdate() {
        assertThat(snapshot(null).tripUpdateAge().isEmpty()).isTrue();
    }

    @Test
    void countsTheFeedsInEveryHealthBucket() {
        assertThat(new OverviewSnapshot.FeedHealth(12, 1, 2, 1).total()).isEqualTo(16);
        assertThat(OverviewSnapshot.FeedHealth.NONE.total()).isEqualTo(0);
    }

    @Test
    void treatsMissingHealthAsAnEmptyBucket() {
        var snapshot = new OverviewSnapshot(0, 0, 0, 0, 0, 0, 0, null, null, null, POLLED_AT);

        assertThat(snapshot.staticHealth()).isEqualTo(OverviewSnapshot.FeedHealth.NONE);
        assertThat(snapshot.realtimeHealth()).isEqualTo(OverviewSnapshot.FeedHealth.NONE);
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
