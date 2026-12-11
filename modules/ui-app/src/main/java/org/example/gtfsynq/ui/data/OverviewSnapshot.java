package org.example.gtfsynq.ui.data;

import java.time.Duration;
import java.time.Instant;
import java.util.Optional;

/// The landing page's numbers, one value per poll.
///
/// A plain value rather than the protocol reply, and one value rather than a setter per card: a
/// signal notifies only when the value changes, so every card on the page reads the same snapshot
/// and two polls can never mix. {@code polledAt} is when the reply was read, so the freshness card
/// ages the newest trip update against the moment the numbers were taken instead of reading the
/// clock a second time.
public record OverviewSnapshot(
        long staticFeeds,
        long realtimeFeeds,
        long routes,
        long stops,
        long trips,
        long liveTripUpdates,
        long liveStopTimeUpdates,
        FeedHealth staticHealth,
        FeedHealth realtimeHealth,
        Instant lastTripUpdateAt,
        Instant polledAt) {

    public OverviewSnapshot {
        staticHealth = staticHealth == null ? FeedHealth.NONE : staticHealth;
        realtimeHealth = realtimeHealth == null ? FeedHealth.NONE : realtimeHealth;
    }

    /// How long ago the newest trip update arrived, or empty when the backend has never held one.
    public Optional<Duration> tripUpdateAge() {
        return lastTripUpdateAt == null ? Optional.empty() : Optional.of(Duration.between(lastTripUpdateAt, polledAt));
    }

    /// How many feeds of one kind are in each state of their last poll.
    public record FeedHealth(long healthy, long warning, long error, long unknown) {

        public static final FeedHealth NONE = new FeedHealth(0, 0, 0, 0);

        public long total() {
            return healthy + warning + error + unknown;
        }
    }
}
