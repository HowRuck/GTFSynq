package org.example.gtfsynq.ingest.service;

import io.opentelemetry.context.Context;
import io.opentelemetry.instrumentation.annotations.WithSpan;
import io.quarkus.runtime.ShutdownEvent;
import jakarta.enterprise.event.Observes;
import jakarta.inject.Singleton;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.example.gtfsynq.ingest.adapter.inbound.http.GtfsStaticFeedDownloader;
import org.example.gtfsynq.ingest.adapter.inbound.http.GtfsStaticFeedDownloader.DownloadedStaticFeed;
import org.example.gtfsynq.ingest.adapter.inbound.http.StaticFeedDownload;
import org.example.gtfsynq.ingest.adapter.inbound.http.StaticFeedDownloadException;
import org.example.gtfsynq.ingest.adapter.inbound.http.StaticFeedRateLimitedException;
import org.example.gtfsynq.ingest.adapter.inbound.http.StaticFeedValidators;
import org.example.gtfsynq.ingest.adapter.outbound.kafka.GtfsFeedPollKafkaProducer;
import org.example.gtfsynq.ingest.adapter.outbound.kafka.GtfsStaticFeedKafkaProducer;
import org.example.gtfsynq.ingest.adapter.outbound.storage.S3StaticFeedStorage;
import org.example.gtfsynq.ingest.config.FeedAuth;
import org.example.gtfsynq.ingest.config.S3StorageProperties;
import org.example.gtfsynq.ingest.service.metrics.StaticFeedMetrics;
import org.example.gtfsynq.ingest.service.metrics.StaticFeedMetrics.Outcome;
import org.example.gtfsynq.shared.protocol.FeedKind;
import org.example.gtfsynq.shared.protocol.PollStatus;
import org.example.gtfsynq.shared.protocol.StaticFeedIngested;
import org.example.gtfsynq.shared.util.GracefulShutdown;
import org.example.gtfsynq.shared.util.SizeFormat;
import software.amazon.awssdk.core.exception.SdkException;

/// Runs the static feed ingestion pipeline for a single source: revalidate the archive against
/// the HTTP validators of the previous poll, store it in object storage and publish an ingestion
/// event when it changed
///
/// A {@code 429 Too Many Requests} answer is not a failure: the feed is skipped until the origin's
/// {@code Retry-After} elapses (or for fifteen minutes when it sent none), so a throttled feed does
/// not log an error and hammer the origin on every static poll.
@Singleton
@Slf4j
@RequiredArgsConstructor
public class GtfsStaticIngestionAsyncService {

    /// Wait applied to a 429 that carries no usable Retry-After.
    private static final Duration DEFAULT_RATE_LIMIT_BACKOFF = Duration.ofMinutes(15);

    private final GtfsStaticFeedDownloader staticFeedDownloader;
    private final S3StaticFeedStorage staticFeedStorage;
    private final GtfsStaticFeedKafkaProducer staticFeedKafkaProducer;
    private final GtfsFeedPollKafkaProducer feedPollProducer;
    private final StaticFeedValidatorCache validatorCache;
    private final StaticFeedMetrics metrics;
    private final S3StorageProperties storageProperties;

    /// Feeds an origin asked us to back off from, keyed by feed id.
    private final Map<String, Instant> rateLimitedUntil = new ConcurrentHashMap<>();

    private final ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor();

    /// Ingests one static feed source.
    ///
    /// A feed the origin reports as not modified is skipped entirely, and so is a feed whose
    /// content is already stored: no upload and no event, so downstream consumers are only woken
    /// up by an actual revision change.
    ///
    /// @param feedId feed source identifier
    /// @param sourceUrl URL of the static feed archive
    /// @param auth authentication material of the feed, applied to the request only
    /// @return a future that completes when the source was processed or failed
    public CompletableFuture<Void> ingestAsync(String feedId, String sourceUrl, FeedAuth auth) {
        if (!storageProperties.enabled()) {
            return CompletableFuture.completedFuture(null);
        }

        // Carry the caller's span (the static poll cycle) onto the virtual thread.
        var context = Context.current();
        return CompletableFuture.runAsync(context.wrap(() -> ingestOne(feedId, sourceUrl, auth)), executor);
    }

    @WithSpan
    void ingestOne(String feedId, String sourceUrl, FeedAuth auth) {
        var deferredUntil = deferredUntil(feedId);
        if (deferredUntil != null) {
            metrics.recordOutcome(feedId, Outcome.RATE_LIMITED);
            log.debug("Static feed {} is rate limited until {}, skipping this poll", feedId, deferredUntil);
            return;
        }

        var knownValidators = validatorCache.get(feedId, sourceUrl);
        var downloadStart = System.nanoTime();

        try {
            var download = staticFeedDownloader.download(feedId, sourceUrl, knownValidators, auth);

            switch (download) {
                case StaticFeedDownload.NotModified notModified -> {
                    validatorCache.put(feedId, sourceUrl, notModified.validators());
                    publishPoll(
                            feedId, sourceUrl, PollStatus.POLL_STATUS_NOT_MODIFIED, 0, null, notModified.validators());
                    metrics.recordNotModified(feedId);
                    metrics.recordOutcome(feedId, Outcome.UNCHANGED);

                    log.info(
                            "Static feed {} is unchanged since the last poll (etag={}, lastModified={}), "
                                    + "skipping download, storage and event",
                            feedId,
                            notModified.validators().etag(),
                            notModified.validators().lastModified());
                }
                case StaticFeedDownload.Downloaded downloaded ->
                    handleDownloaded(feedId, sourceUrl, downloaded.feed(), System.nanoTime() - downloadStart);
            }
        } catch (StaticFeedRateLimitedException e) {
            // A 429 is the origin asking us to slow down, not an operational failure: no stack
            // trace, and the feed is skipped until Retry-After (or a conservative default).
            var delay = e.retryAfter() == null ? DEFAULT_RATE_LIMIT_BACKOFF : e.retryAfter();
            var until = Instant.now().plus(delay);
            rateLimitedUntil.put(feedId, until);
            metrics.recordDownloadFailure(feedId, System.nanoTime() - downloadStart);
            metrics.recordOutcome(feedId, Outcome.RATE_LIMITED);
            publishPoll(feedId, sourceUrl, PollStatus.POLL_STATUS_RATE_LIMITED, 0, null, null);
            log.warn("Static feed {} ({}) is rate limited (HTTP 429); next attempt after {}", feedId, sourceUrl, until);
        } catch (StaticFeedDownloadException e) {
            metrics.recordDownloadFailure(feedId, System.nanoTime() - downloadStart);
            metrics.recordOutcome(feedId, Outcome.FAILED);
            publishPoll(feedId, sourceUrl, PollStatus.POLL_STATUS_HTTP_ERROR, 0, null, null);
            log.error("Static feed {} ({}) could not be downloaded", feedId, sourceUrl, e);
        } catch (Exception e) {
            metrics.recordOutcome(feedId, Outcome.FAILED);
            publishPoll(feedId, sourceUrl, PollStatus.POLL_STATUS_ERROR, 0, null, null);
            log.error("Unexpected error ingesting static feed {} ({})", feedId, sourceUrl, e);
        }
    }

    /// Instant until which the origin asked us not to retry, or {@code null} when the feed may be
    /// polled now. Expired entries are dropped while checking, so the map only holds active limits.
    private Instant deferredUntil(String feedId) {
        var until = rateLimitedUntil.get(feedId);
        if (until == null) {
            return null;
        }
        if (Instant.now().isBefore(until)) {
            return until;
        }
        rateLimitedUntil.remove(feedId, until);
        return null;
    }

    private void handleDownloaded(String feedId, String sourceUrl, DownloadedStaticFeed feed, long downloadNanos) {
        metrics.recordDownload(feedId, downloadNanos, feed.sizeBytes());

        try {
            if (storeAndPublish(feedId, sourceUrl, feed)) {
                // Only a revision that actually reached object storage may be revalidated by
                // the next poll; remembering a failed attempt would let a 304 hide the retry.
                validatorCache.put(feedId, sourceUrl, feed.validators());
                publishPoll(
                        feedId,
                        sourceUrl,
                        PollStatus.POLL_STATUS_OK,
                        feed.sizeBytes(),
                        feed.sha256(),
                        feed.validators());
            } else {
                publishPoll(feedId, sourceUrl, PollStatus.POLL_STATUS_ERROR, feed.sizeBytes(), feed.sha256(), null);
            }
        } finally {
            staticFeedDownloader.discard(feed);
        }
    }

    private void publishPoll(
            String feedId,
            String sourceUrl,
            PollStatus status,
            long sizeBytes,
            String sha256,
            StaticFeedValidators validators) {
        feedPollProducer.publish(FeedKind.FEED_KIND_STATIC, feedId, sourceUrl, status, sizeBytes, sha256, validators);
    }

    void shutdown(@Observes ShutdownEvent event) {
        GracefulShutdown.shutdown(executor);
    }

    private boolean storeAndPublish(String feedId, String sourceUrl, DownloadedStaticFeed feed) {
        var objectKey = staticFeedStorage.objectKey(feedId, feed.sha256());

        try {
            if (staticFeedStorage.exists(objectKey)) {
                metrics.recordOutcome(feedId, Outcome.UNCHANGED);
                log.info("Static feed {} is unchanged (sha256={}), skipping storage and event", feedId, feed.sha256());
                return true;
            }

            var metadata = new LinkedHashMap<String, String>();
            metadata.put("sha256", feed.sha256());
            putIfPresent(metadata, "source-etag", feed.validators().etag());
            putIfPresent(metadata, "source-last-modified", feed.validators().lastModified());

            var etag = staticFeedStorage.put(objectKey, feed.file(), metadata);

            staticFeedKafkaProducer.send(StaticFeedIngested.newBuilder()
                    .setFeedId(feedId)
                    .setBucket(staticFeedStorage.bucket())
                    .setObjectKey(objectKey)
                    .setSourceUrl(sourceUrl)
                    .setSizeBytes(feed.sizeBytes())
                    .setSha256(feed.sha256())
                    .setIngestedAtEpochSeconds(Instant.now().getEpochSecond())
                    .setEtag(Objects.requireNonNullElse(etag, ""))
                    .setSourceEtag(Objects.requireNonNullElse(feed.validators().etag(), ""))
                    .setSourceLastModified(
                            Objects.requireNonNullElse(feed.validators().lastModified(), ""))
                    .build());

            metrics.recordOutcome(feedId, Outcome.SUCCESS);

            log.info(
                    "Stored static feed {} as s3://{}/{} of size {}",
                    feedId,
                    staticFeedStorage.bucket(),
                    objectKey,
                    SizeFormat.humanBytes(feed.sizeBytes()));

            return true;
        } catch (SdkException e) {
            metrics.recordOutcome(feedId, Outcome.FAILED);
            log.error("Failed to store static feed {} from {}", feedId, sourceUrl, e);
            return false;
        }
    }

    private static void putIfPresent(LinkedHashMap<String, String> metadata, String key, String value) {
        if (value != null && !value.isBlank()) {
            metadata.put(key, value);
        }
    }
}
