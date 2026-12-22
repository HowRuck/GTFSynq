package org.example.gtfsynq.ingest.service.metrics;

import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import jakarta.inject.Singleton;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/// Metrics for realtime GTFS-RT feed freshness.
///
/// The GTFS-RT {@code FeedHeader.timestamp} is the origin's own notion of when the feed was
/// generated. Comparing it against the local clock shows how stale the data is, independently
/// of when the poll happened to run — a feed that is polled on schedule but whose origin stops
/// updating the timestamp would otherwise look healthy.
///
/// The gauge is registered per feed the first time a header with a timestamp is parsed and
/// holds the most recently observed feed timestamp. It only moves when a newer timestamp
/// arrives, so a feed whose origin stops advancing the clock shows a steadily growing lag.
@Singleton
public class RealtimeFeedMetrics {

    private static final double MILLIS_PER_SECOND = 1000.0;

    private final MeterRegistry registry;

    private final Map<String, AtomicLong> lastFeedTimestampMillis = new ConcurrentHashMap<>();

    private final Set<String> gaugesRegistered = ConcurrentHashMap.newKeySet();

    public RealtimeFeedMetrics(MeterRegistry registry) {
        this.registry = registry;
    }

    /// Records the feed header timestamp observed for one feed. The gauge reports the age of
    /// the newest timestamp seen so far; an older timestamp does not move it backwards.
    ///
    /// @param feedId feed source identifier
    /// @param feedTimestampEpochMillis the {@code FeedHeader.timestamp} as epoch milliseconds
    public void recordFeedTimestamp(String feedId, long feedTimestampEpochMillis) {
        var holder = lastFeedTimestampMillis.computeIfAbsent(feedId, id -> new AtomicLong(feedTimestampEpochMillis));
        holder.accumulateAndGet(feedTimestampEpochMillis, Math::max);
        registerLagGauge(feedId);
    }

    private void registerLagGauge(String feedId) {
        if (!gaugesRegistered.add(feedId)) {
            return;
        }

        Gauge.builder(
                        "gtfs.realtime.feed.lag.seconds",
                        lastFeedTimestampMillis.get(feedId),
                        value -> lagSeconds(value.get()))
                .description("Age of the newest GTFS-RT FeedHeader timestamp observed for this feed")
                .tag("feed", feedId)
                .register(registry);
    }

    private static double lagSeconds(long feedTimestampEpochMillis) {
        return Math.max(0.0, (System.currentTimeMillis() - feedTimestampEpochMillis) / MILLIS_PER_SECOND);
    }
}
