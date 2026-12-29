package org.example.gtfsynq.store.adapter.outbound.clickhouse;

import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import lombok.extern.slf4j.Slf4j;
import org.eclipse.microprofile.config.inject.ConfigProperty;
import org.example.gtfsynq.store.service.metrics.ClickHouseWriteMetrics;

/// Mirrors the bookkeeping tables ({@code feeds}, {@code feed_poll_state},
/// {@code static_ingestion_runs}, {@code static_ingestion_violations}) into ClickHouse.
///
/// Every method reads the row back from PostgreSQL after the PostgreSQL write committed
/// (via {@link ClickHouseCopy}), so the ClickHouse copy carries exactly the values the
/// upsert produced - including the conditional CASE logic of {@code feed_poll_state} - instead
/// of re-implementing it. All writes are best-effort: a failure is logged and never fails the
/// PostgreSQL write.
///
/// The ClickHouse tables use ReplacingMergeTree keyed like the Postgres primary keys, with
/// {@code last_polled_at} / {@code updated_at} as the version, which reproduces the Postgres
/// "an older event never overwrites a newer row" guard natively.
@ApplicationScoped
@Slf4j
public class ClickHouseBookkeepingMirror {

    private final ClickHouseCopy copy;
    private final ClickHouseWriteMetrics metrics;
    private final boolean enabled;

    @Inject
    public ClickHouseBookkeepingMirror(
            ClickHouseCopy copy,
            ClickHouseWriteMetrics metrics,
            @ConfigProperty(name = "gtfsynq.clickhouse.enabled", defaultValue = "false") boolean enabled) {
        this.copy = copy;
        this.metrics = metrics;
        this.enabled = enabled;
    }

    /// Mirrors one {@code feed_poll_state} row, identified by its Postgres primary key.
    public void mirrorPollState(String kind, String feedId, String sourceUrl) {
        if (!enabled) {
            return;
        }
        try {
            copy.copyWhere(
                    "feed_poll_state",
                    "gtfsynq.feed_poll_state",
                    "kind = CAST(? AS feed_kind) AND feed_id = ? AND source_url = ?",
                    List.of(kind, feedId, sourceUrl),
                    Map.of());
        } catch (SQLException e) {
            metrics.recordFailure("bookkeeping");
            log.warn("Could not mirror feed poll state of {} to ClickHouse", feedId, e);
        }
    }

    /// Mirrors one {@code feeds} registry row.
    public void mirrorFeedCountry(String feedId) {
        if (!enabled) {
            return;
        }
        try {
            copy.copyWhere("feeds", "gtfsynq.feeds", "feed_id = ?", List.of(feedId), extraUpdatedAt());
        } catch (SQLException e) {
            metrics.recordFailure("bookkeeping");
            log.warn("Could not mirror feed registry row of {} to ClickHouse", feedId, e);
        }
    }

    /// Mirrors one {@code static_ingestion_runs} row after any stage change.
    public void mirrorRun(long runId) {
        if (!enabled) {
            return;
        }
        try {
            copy.copyWhere(
                    "static_ingestion_runs",
                    "gtfsynq.static_ingestion_runs",
                    "run_id = ?",
                    List.of(runId),
                    extraUpdatedAt());
        } catch (SQLException e) {
            metrics.recordFailure("bookkeeping");
            log.warn("Could not mirror static ingestion run {} to ClickHouse", runId, e);
        }
    }

    /// Mirrors the retained validation samples of one run. Called exactly once per run, at the
    /// same point the Postgres insert happens, so a plain append cannot duplicate.
    public void mirrorViolations(long runId) {
        if (!enabled) {
            return;
        }
        try {
            copy.copyWhere(
                    "static_ingestion_violations",
                    "gtfsynq.static_ingestion_violations",
                    "run_id = ?",
                    List.of(runId),
                    Map.of());
        } catch (SQLException e) {
            metrics.recordFailure("bookkeeping");
            log.warn("Could not mirror validation samples of run {} to ClickHouse", runId, e);
        }
    }

    /// One-time backfill at startup: the small bookkeeping tables in full, so the ClickHouse
    /// backend can serve the feeds views immediately. Dev-scale volumes; a production backfill
    /// would bound the runs/violations copy by date.
    public void backfill() {
        if (!enabled) {
            return;
        }
        try {
            copy.copyWhere("feeds", "gtfsynq.feeds", "", List.of(), extraUpdatedAt());
            copy.copyAll("feed_poll_state", "gtfsynq.feed_poll_state");
            copy.copyWhere("static_ingestion_runs", "gtfsynq.static_ingestion_runs", "", List.of(), extraUpdatedAt());
            copy.copyAll("static_ingestion_violations", "gtfsynq.static_ingestion_violations");
            log.info("Backfilled ClickHouse bookkeeping tables");
        } catch (SQLException e) {
            metrics.recordFailure("bookkeeping");
            log.warn("ClickHouse bookkeeping backfill failed", e);
        }
    }

    /// The {@code updated_at} version column the ClickHouse bookkeeping tables carry but
    /// Postgres does not.
    private static Map<String, Object> extraUpdatedAt() {
        var extra = new LinkedHashMap<String, Object>();
        extra.put("updated_at", Timestamp.from(Instant.now()));
        return extra;
    }
}
