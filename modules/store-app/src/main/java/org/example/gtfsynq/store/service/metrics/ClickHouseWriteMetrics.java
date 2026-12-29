package org.example.gtfsynq.store.service.metrics;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import java.util.concurrent.TimeUnit;

/// Metrics for the ClickHouse dual-write (A/B test, docs/clickhouse-evaluation.md), so the
/// ingestion side of the comparison is measurable next to the PostgreSQL write metrics
/// ({@code gtfs.sink.db.write}).
///
/// - {@code gtfs.sink.clickhouse.write.duration} timer, tag {@code op}: wall-clock duration of
///   one dual-write operation (descriptors, history, hot_trips, hot_stops, static_feed,
///   bookkeeping, merge, schema). Histogram buckets enabled for percentile queries.
/// - {@code gtfs.sink.clickhouse.write.rows} counter, tag {@code table}: rows mirrored.
/// - {@code gtfs.sink.clickhouse.write.failures} counter, tag {@code op}: failed dual-writes;
///   the PostgreSQL write already succeeded, so this measures how far the mirror lags.
@ApplicationScoped
public class ClickHouseWriteMetrics {

    private final MeterRegistry registry;

    @Inject
    public ClickHouseWriteMetrics(MeterRegistry registry) {
        this.registry = registry;
    }

    public void recordWrite(String op, long nanos) {
        Timer.builder("gtfs.sink.clickhouse.write.duration")
                .description("Duration of one ClickHouse dual-write operation")
                .tag("op", op)
                .publishPercentileHistogram()
                .register(registry)
                .record(nanos, TimeUnit.NANOSECONDS);
    }

    public void recordRows(String table, long rows) {
        Counter.builder("gtfs.sink.clickhouse.write.rows")
                .description("Rows mirrored into ClickHouse")
                .tag("table", table)
                .register(registry)
                .increment(rows);
    }

    public void recordFailure(String op) {
        Counter.builder("gtfs.sink.clickhouse.write.failures")
                .description("Failed ClickHouse dual-writes (PostgreSQL keeps the data)")
                .tag("op", op)
                .register(registry)
                .increment();
    }
}
