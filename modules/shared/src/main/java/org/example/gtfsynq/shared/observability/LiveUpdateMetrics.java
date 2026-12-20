package org.example.gtfsynq.shared.observability;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import jakarta.inject.Singleton;
import java.util.Locale;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;

/// Counts live GTFS-RT trip updates and stop time updates at every deduplication stage.
///
/// One meter, {@code gtfs.live.updates}, is recorded by two apps: ingest-app records the stream
/// stages while polling a feed, store-app records the database stages while consuming the Kafka
/// topic. The {@code application} common tag from {@link ApplicationTagConfiguration} tells the
/// two apart, so a single funnel query spans both apps:
///
/// - `raw` — read off the feed stream before any deduplication; also counts entities later
///   skipped as invalid, which {@code gtfs.ingest.skipped.invalid} meters separately
/// - `after_stream` — survived the ingest app's off-heap deduplication and was published to Kafka
/// - `before_db` — consumed from Kafka, before the store app's database deduplication
/// - `after_db` — survived database deduplication and was buffered for the batch write
///
/// Only trip updates are counted, never vehicle positions or alerts; a trip update's stop time
/// updates are counted alongside it under the same stage. What the batch write actually persists
/// is metered separately by {@code gtfs.sink.entities.count}.
@Singleton
public class LiveUpdateMetrics {

    /// The deduplication stage a count was taken at.
    public enum Stage {
        /// Read off the feed stream, before stream ingestion deduplication.
        RAW,
        /// Survived stream ingestion deduplication and was published to Kafka.
        AFTER_STREAM,
        /// Consumed from Kafka, before database deduplication.
        BEFORE_DB,
        /// Survived database deduplication and was buffered for the write.
        AFTER_DB
    }

    /// The kind of live update counted.
    public enum Kind {
        /// A GTFS-RT trip update entity.
        TRIP_UPDATE,
        /// One stop time update inside a trip update.
        STOP_TIME_UPDATE
    }

    private record Key(String feedId, Kind kind, Stage stage) {}

    private final MeterRegistry registry;

    private final ConcurrentMap<Key, Counter> counters = new ConcurrentHashMap<>();

    public LiveUpdateMetrics(MeterRegistry registry) {
        this.registry = registry;
    }

    /// Records {@code count} updates of one kind at one stage for one feed. Non-positive counts
    /// are ignored, so a trip update that carries no stop time updates registers no stop-time
    /// series.
    ///
    /// @param feedId feed source identifier
    /// @param kind the kind of update counted
    /// @param stage the deduplication stage the count was taken at
    /// @param count how many updates to add
    public void record(String feedId, Kind kind, Stage stage, long count) {
        if (count <= 0) {
            return;
        }
        counters.computeIfAbsent(
                        new Key(feedId, kind, stage),
                        key -> Counter.builder("gtfs.live.updates")
                                .description("Live GTFS-RT updates by kind and deduplication stage")
                                .tag("feed", key.feedId())
                                .tag("kind", key.kind().name().toLowerCase(Locale.ROOT))
                                .tag("stage", key.stage().name().toLowerCase(Locale.ROOT))
                                .register(registry))
                .increment(count);
    }
}
