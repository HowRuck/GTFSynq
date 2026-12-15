package org.example.gtfsynq.ui.data;

import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import org.jspecify.annotations.Nullable;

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
        @Nullable Instant lastTripUpdateAt,
        Instant polledAt) {

    /// Accepts absent health buckets and normalises them to {@link FeedHealth#NONE}.
    public OverviewSnapshot(
            long staticFeeds,
            long realtimeFeeds,
            long routes,
            long stops,
            long trips,
            long liveTripUpdates,
            long liveStopTimeUpdates,
            @Nullable FeedHealth staticHealth,
            @Nullable FeedHealth realtimeHealth,
            @Nullable Instant lastTripUpdateAt,
            Instant polledAt) {
        this.staticFeeds = staticFeeds;
        this.realtimeFeeds = realtimeFeeds;
        this.routes = routes;
        this.stops = stops;
        this.trips = trips;
        this.liveTripUpdates = liveTripUpdates;
        this.liveStopTimeUpdates = liveStopTimeUpdates;
        this.staticHealth = staticHealth == null ? FeedHealth.NONE : staticHealth;
        this.realtimeHealth = realtimeHealth == null ? FeedHealth.NONE : realtimeHealth;
        this.lastTripUpdateAt = lastTripUpdateAt;
        this.polledAt = polledAt;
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
