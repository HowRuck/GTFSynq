package org.example.gtfsynq.store.service;

import io.quarkus.scheduler.Scheduled;
import jakarta.inject.Singleton;
import java.sql.SQLException;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.example.gtfsynq.store.adapter.outbound.clickhouse.ClickHouseMergeMirror;
import org.example.gtfsynq.store.adapter.outbound.database.StaticStopMergeRepository;
import org.example.gtfsynq.store.config.StaticMergeProperties;

/// Recomputes the cross-feed stop merge ({@code stop_clusters} + {@code static_stop_aliases})
/// whenever a static feed landed a new revision since the last merge.
///
/// The job is debounced by the digest check in {@code stop_merge_state}: with feeds polling every
/// few minutes it runs at most once per {@code gtfsynq.static.merge.interval} and only when
/// something actually changed. The store app runs as a single instance, so the scheduled runs
/// cannot overlap a feed's revision swap in a way that mixes revisions - the swap is atomic per
/// feed, and the merge reads the committed state.
@Singleton
@Slf4j
@RequiredArgsConstructor
public class StaticStopMergeService {

    /// What one {@link #mergeIfDirty()} call concluded.
    public enum Outcome {
        DISABLED,
        UP_TO_DATE,
        MERGED,
        FAILED
    }

    private final StaticStopMergeRepository repository;

    private final StaticMergeProperties properties;

    private final ClickHouseMergeMirror clickHouseMergeMirror;

    @Scheduled(every = "{gtfsynq.static.merge.interval}")
    public void mergeStopsOnSchedule() {
        try {
            mergeIfDirty();
        } catch (RuntimeException e) {
            log.warn("Cross-feed stop merge failed; the next scheduled run retries", e);
        }
    }

    /// Merges when dirty; a no-op when the merge is disabled or every feed's digest was already
    /// merged.
    public Outcome mergeIfDirty() {
        if (!properties.enabled()) {
            return Outcome.DISABLED;
        }
        try {
            if (!repository.mergeNeeded()) {
                return Outcome.UP_TO_DATE;
            }
            var started = System.nanoTime();
            var pairs = repository.candidatePairs(
                    properties.radiusMeters(), properties.nameThreshold(), properties.locationTypes());
            var members = StopClusterer.clusterKeys(pairs);
            var stats = repository.replaceMergeTables(members, pairs.size());
            // A/B test: mirror the replaced merge tables into ClickHouse (async, best-effort).
            clickHouseMergeMirror.afterMergeAsync();
            log.info(
                    "Cross-feed stop merge: {} matched pairs, {} clusters, {} aliases in {} ms",
                    stats.pairs(),
                    stats.clusters(),
                    stats.aliases(),
                    (System.nanoTime() - started) / 1_000_000);
            return Outcome.MERGED;
        } catch (SQLException e) {
            log.error("Cross-feed stop merge failed; the merge tables keep their previous content", e);
            return Outcome.FAILED;
        }
    }
}
