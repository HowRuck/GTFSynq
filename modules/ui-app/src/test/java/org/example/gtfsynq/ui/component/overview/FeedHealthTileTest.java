package org.example.gtfsynq.ui.component.overview;

import static org.assertj.core.api.Assertions.*;

import com.google.protobuf.Timestamp;
import java.time.Instant;
import org.example.gtfsynq.shared.protocol.PollStatus;
import org.example.gtfsynq.shared.protocol.query.StaticFeed;
import org.junit.jupiter.api.Test;

class FeedHealthTileTest {

    private static final Instant NOW = Instant.parse("2026-11-13T12:00:00Z");

    @Test
    void successfulRecentPollIsHealthy() {
        assertThat(FeedHealthTile.health(polled(PollStatus.POLL_STATUS_OK, NOW.minusSeconds(30)), NOW))
                .isEqualTo("feed-tile-ok");
    }

    @Test
    void rateLimitedPollIsWarning() {
        assertThat(FeedHealthTile.health(polled(PollStatus.POLL_STATUS_RATE_LIMITED, NOW.minusSeconds(30)), NOW))
                .isEqualTo("feed-tile-warning");
    }

    @Test
    void failedPollIsErrorEvenWhenRecent() {
        assertThat(FeedHealthTile.health(polled(PollStatus.POLL_STATUS_HTTP_ERROR, NOW.minusSeconds(30)), NOW))
                .isEqualTo("feed-tile-error");
    }

    @Test
    void successfulPollOlderThanTheStaleLimitIsWarning() {
        var justInside = NOW.minus(FeedHealthTile.STALE_AFTER_POLL).plusSeconds(1);
        var justOutside = NOW.minus(FeedHealthTile.STALE_AFTER_POLL).minusSeconds(1);

        assertThat(FeedHealthTile.health(polled(PollStatus.POLL_STATUS_OK, justInside), NOW))
                .isEqualTo("feed-tile-ok");
        assertThat(FeedHealthTile.health(polled(PollStatus.POLL_STATUS_OK, justOutside), NOW))
                .isEqualTo("feed-tile-warning");
    }

    @Test
    void feedWithoutAnyPollIsUnknown() {
        assertThat(FeedHealthTile.health(StaticFeed.getDefaultInstance(), NOW)).isEqualTo("feed-tile-unknown");
    }

    @Test
    void stalenessNeedsAPollTime() {
        assertThat(FeedHealthTile.isStale(StaticFeed.getDefaultInstance(), NOW)).isEqualTo(false);
    }

    private static StaticFeed polled(PollStatus status, Instant at) {
        return StaticFeed.newBuilder()
                .setFeedId("gtfs-de")
                .setPollStatus(status)
                .setLastPolledAt(
                        Timestamp.newBuilder().setSeconds(at.getEpochSecond()).build())
                .build();
    }
}
