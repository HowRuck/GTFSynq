package org.example.gtfsynq.ingest.service;

import io.opentelemetry.instrumentation.annotations.WithSpan;
import io.quarkus.scheduler.Scheduled;
import jakarta.inject.Singleton;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import lombok.extern.slf4j.Slf4j;
import org.eclipse.microprofile.config.inject.ConfigProperty;
import org.example.gtfsynq.ingest.config.FeedAuth;
import org.example.gtfsynq.ingest.config.GtfsProperties;
import org.example.gtfsynq.ingest.config.S3StorageProperties;
import org.example.gtfsynq.ingest.service.metrics.StaticFeedMetrics;
import org.example.gtfsynq.ingest.service.metrics.StaticFeedMetrics.Outcome;

/// Ingests the static feeds of all configured sources, each on its own cadence.
///
/// Every source with a static URL polls on its `static-config.poll-interval-seconds` interval.
/// A scheduled tick (`gtfsynq.static-polling.interval`) checks which feeds are due and processes
/// them **sequentially, one download at a time**: static archives are large, so concurrent
/// downloads would saturate network, disk and object storage. A feed's next poll is due one
/// interval after its previous poll *completed* (fixed delay), which also staggers the feeds
/// naturally. A tick that fires while a sequence is still running is skipped, not queued.
///
/// Feeds that have never been polled are due immediately, so the first tick after startup
/// starts the sequence. Conditional requests keep an unchanged poll down to a header exchange.
@Singleton
@Slf4j
public class GtfsStaticIngestionService {

    private final GtfsProperties gtfsConfig;
    private final GtfsStaticIngestionAsyncService ingestionAsyncService;
    private final StaticFeedMetrics metrics;
    private final S3StorageProperties storageProperties;
    private final boolean staticPollingEnabled;
    private final AtomicBoolean isRunning = new AtomicBoolean(false);

    /// Completion time of each feed's last poll, keyed by feed id. Absent means never polled.
    private final Map<String, Instant> lastPollAt = new ConcurrentHashMap<>();

    public GtfsStaticIngestionService(
            GtfsProperties gtfsConfig,
            GtfsStaticIngestionAsyncService ingestionAsyncService,
            StaticFeedMetrics metrics,
            S3StorageProperties storageProperties,
            @ConfigProperty(name = "gtfsynq.static-polling.enabled", defaultValue = "true")
                    boolean staticPollingEnabled) {
        this.gtfsConfig = gtfsConfig;
        this.ingestionAsyncService = ingestionAsyncService;
        this.metrics = metrics;
        this.storageProperties = storageProperties;
        this.staticPollingEnabled = staticPollingEnabled;
    }

    /// One configured static feed: where to download, with which auth, and how often.
    ///
    /// @param feedId feed source identifier
    /// @param url URL of the static feed archive
    /// @param auth authentication material, applied to the request only
    /// @param interval poll cadence of this feed
    record StaticFeed(String feedId, String url, FeedAuth auth, Duration interval) {}

    /// Scheduled tick: processes the due static feeds sequentially, one at a time.
    @Scheduled(every = "{gtfsynq.static-polling.interval}")
    @WithSpan
    public void process() {
        if (!staticPollingEnabled || !storageProperties.enabled()) {
            log.debug("Static polling is disabled, skipping this iteration");
            return;
        }

        if (!isRunning.compareAndSet(false, true)) {
            metrics.recordCycleSkipped();
            log.info("Previous static ingestion is still running, skipping this iteration");
            return;
        }

        var startNanos = System.nanoTime();

        try {
            var feeds = staticFeeds();
            metrics.recordFeedsConfigured(feeds.size());

            if (feeds.isEmpty()) {
                log.debug("No static feed sources configured, skipping static ingestion");
                return;
            }

            var due = dueFeeds(feeds, Instant.now());
            if (due.isEmpty()) {
                log.debug("No static feed is due, skipping static ingestion");
                return;
            }

            log.debug("Starting sequential static ingestion for {} of {} feeds", due.size(), feeds.size());
            for (var feed : due) {
                processOne(feed);
            }

            log.info("Static ingestion finished in {}ms", (System.nanoTime() - startNanos) / 1_000_000);
        } catch (Exception e) {
            log.error("Critical error during static ingestion", e);
        } finally {
            metrics.recordCycleDuration(System.nanoTime() - startNanos);
            isRunning.set(false);
        }
    }

    /// All configured static feeds, in configuration order.
    List<StaticFeed> staticFeeds() {
        var feeds = new ArrayList<StaticFeed>();
        for (var entry : gtfsConfig.sources().entrySet()) {
            var staticConfig = entry.getValue().staticConfig();
            var url = staticConfig.url().filter(u -> !u.isBlank());
            if (url.isPresent()) {
                feeds.add(new StaticFeed(
                        entry.getKey(),
                        url.get(),
                        staticConfig.feedAuth(),
                        Duration.ofSeconds(staticConfig.pollIntervalSeconds())));
            }
        }
        return feeds;
    }

    /// The feeds whose interval has elapsed since their last poll completed. Feeds that have
    /// never been polled are due immediately.
    List<StaticFeed> dueFeeds(List<StaticFeed> feeds, Instant now) {
        return feeds.stream()
                .filter(feed -> {
                    var last = lastPollAt.get(feed.feedId());
                    return last == null || !now.isBefore(last.plus(feed.interval()));
                })
                .toList();
    }

    /// Records a feed's poll completion; its next poll is due one interval later.
    void markPolled(String feedId, Instant at) {
        lastPollAt.put(feedId, at);
    }

    /// Processes one feed to completion before the next starts, bounded by a timeout. One
    /// feed's failure never aborts the sequence.
    ///
    /// The timeout releases the sequence but does not interrupt the download, so a timed out
    /// attempt is recorded here rather than left to the download's own — possibly never
    /// arriving — outcome; that download may still be running when the next feed starts.
    private void processOne(StaticFeed feed) {
        try {
            ingestionAsyncService
                    .ingestAsync(feed.feedId(), feed.url(), feed.auth())
                    .orTimeout(gtfsConfig.staticFeedTimeoutSeconds(), TimeUnit.SECONDS)
                    .join();
        } catch (Exception e) {
            metrics.recordOutcome(feed.feedId(), isTimeout(e) ? Outcome.TIMEOUT : Outcome.FAILED);
            log.error("Static feed {} ({}) failed", feed.feedId(), feed.url(), e);
        } finally {
            markPolled(feed.feedId(), Instant.now());
        }
    }

    private static boolean isTimeout(Throwable ex) {
        return ex instanceof TimeoutException
                || ex instanceof CompletionException && ex.getCause() instanceof TimeoutException;
    }
}
