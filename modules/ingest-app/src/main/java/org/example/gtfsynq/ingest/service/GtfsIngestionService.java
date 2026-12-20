package org.example.gtfsynq.ingest.service;

import io.quarkus.runtime.StartupEvent;
import io.quarkus.scheduler.Scheduler;
import jakarta.enterprise.event.Observes;
import jakarta.inject.Singleton;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.example.gtfsynq.ingest.config.FeedAuth;
import org.example.gtfsynq.ingest.config.GtfsProperties;

/// Registers and runs the realtime GTFS feed polls.
///
/// Every realtime feed URL gets its own programmatic scheduler job on its source's
/// `poll-interval-seconds` cadence, registered at startup. This replaces the previous single
/// global tick, which polled every URL on every fire regardless of the configured interval.
///
/// A feed whose previous poll is still running when its job fires again is skipped (not
/// queued): real-time GTFS data is ephemeral, and backpressure via skip is preferred over
/// falling further behind on every fire.
@Singleton
@Slf4j
@RequiredArgsConstructor
public class GtfsIngestionService {

    /// Identity prefix of the programmatic realtime polling jobs.
    private static final String JOB_PREFIX = "gtfs-realtime-";

    private final GtfsProperties gtfsConfig;
    private final GtfsIngestionAsyncService ingestionAsyncService;
    private final Scheduler scheduler;
    private final Set<String> inFlight = ConcurrentHashMap.newKeySet();

    /// Registers one scheduler job per realtime feed URL, each firing on its source's
    /// configured poll interval.
    ///
    /// The scheduler starts before regular StartupEvent observers, so the jobs can be
    /// registered directly here. When the scheduler is not started — disabled via
    /// `quarkus.scheduler.enabled` (the %test profile) — registration is skipped and no feed
    /// is polled.
    void registerJobs(@Observes StartupEvent event) {
        if (!scheduler.isStarted()) {
            log.info("Scheduler is not started, skipping realtime feed job registration");
            return;
        }

        var jobs = 0;
        for (var source : gtfsConfig.sources().entrySet()) {
            var realtime = source.getValue().realtimeConfig();
            var urls = realtime.urls().orElse(List.of());
            if (urls.isEmpty()) {
                continue;
            }

            var feedId = source.getKey();
            var auth = realtime.feedAuth();
            var interval = realtime.pollIntervalSeconds() + "s";

            for (var i = 0; i < urls.size(); i++) {
                var url = urls.get(i);
                scheduler
                        .newJob(JOB_PREFIX + feedId + "-" + i)
                        .setInterval(interval)
                        .setTask(_ -> submitFeed(feedId, url, auth))
                        .schedule();
                jobs++;
            }
        }

        log.info("Registered {} realtime feed polling jobs", jobs);
    }

    /// Submits a single feed URL for async processing, bounded by a timeout
    ///
    /// @param feedId The ID of the feed
    /// @param url    The realtime feed URL
    /// @param auth   The authentication material of the feed, applied to the request only
    /// @return a future that completes when the feed was processed or failed
    private CompletableFuture<Void> submitFeed(String feedId, String url, FeedAuth auth) {
        var key = feedId + "\0" + url;

        if (!inFlight.add(key)) {
            log.warn("Feed {} ({}) is still processing from a previous poll, skipping this iteration", feedId, url);
            return CompletableFuture.completedFuture(null);
        }

        return ingestionAsyncService
                .processFeedUrlAsync(feedId, url, auth)
                .orTimeout(gtfsConfig.feedTimeoutSeconds(), TimeUnit.SECONDS)
                .whenComplete((_, _) -> inFlight.remove(key))
                .exceptionally(ex -> {
                    log.error("Feed {} ({}) failed", feedId, url, ex);
                    return null;
                });
    }
}
