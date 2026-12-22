package org.example.gtfsynq.ingest.service;

import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import io.opentelemetry.instrumentation.annotations.WithSpan;
import jakarta.enterprise.context.ApplicationScoped;
import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.TimeUnit;
import lombok.extern.slf4j.Slf4j;
import org.eclipse.microprofile.config.inject.ConfigProperty;
import org.example.gtfsynq.ingest.adapter.inbound.http.ContentDecoder;
import org.example.gtfsynq.ingest.adapter.inbound.http.StaticFeedValidators;
import org.example.gtfsynq.ingest.adapter.inbound.protobuf.GtfsNativeFilter;
import org.example.gtfsynq.ingest.adapter.outbound.kafka.GtfsFeedPollKafkaProducer;
import org.example.gtfsynq.ingest.config.FeedAuth;
import org.example.gtfsynq.ingest.config.HttpTimeouts;
import org.example.gtfsynq.ingest.service.exception.GtfsIngestionException;
import org.example.gtfsynq.shared.protocol.BinaryFeedEntityWithMetadata;
import org.example.gtfsynq.shared.protocol.FeedKind;
import org.example.gtfsynq.shared.protocol.PollStatus;
import org.example.gtfsynq.shared.util.SizeFormat;

/// Polls realtime GTFS feeds over HTTP and streams the protobuf payloads straight from the
/// socket into the native parser, at constant memory.
///
/// Requests carry an `Accept-Encoding` header from `gtfsynq.http.accept-encoding` (default
/// `gzip, deflate, identity` — everything the decoder supports). The JDK HttpClient never
/// decompresses responses, so the body stream is wrapped according to its Content-Encoding:
/// gzip and deflate are decompressed on the fly, identity passes through, and anything else
/// fails the poll with a clear error instead of feeding compressed bytes to the parser. The
/// poll outcome's digest and size are metered over the decoded bytes as the parser consumes
/// them.
///
/// Requests also carry a `User-Agent` header from `gtfsynq.http.user-agent` (default
/// {@link #DEFAULT_USER_AGENT}). Left blank, the JDK HttpClient's own `Java-http-client/<version>`
/// shows through, which names the runtime rather than the application; some origins refuse
/// generic agents, so the default here identifies GTFSynq.
///
/// A parse failure mid-stream cannot be retried on the same bytes — the stream is consumed —
/// so a failed poll is retried by the next scheduled poll instead of within this one.
@ApplicationScoped
@Slf4j
public class GtfsPollingService {

    /// The Accept-Encoding default: every encoding the decoder supports, so servers can
    /// compress and the poll decodes on the fly; identity remains as the fallback.
    static final String DEFAULT_ACCEPT_ENCODING = "gzip, deflate, identity";

    /// The User-Agent default. Left unset, the JDK HttpClient sends `Java-http-client/<version>`,
    /// which names the runtime rather than the application; this default identifies GTFSynq and
    /// links to its repository. Any value satisfies the origins that demand the header.
    static final String DEFAULT_USER_AGENT = "GTFSynq (+https://github.com/HowRuck/GTFSynq)";

    private final HttpClient httpClient;
    private final HttpTimeouts httpTimeouts;
    private final GtfsNativeFilter nativeFilter;
    private final GtfsFeedPollKafkaProducer feedPollProducer;
    private final MeterRegistry registry;
    private final String acceptEncoding;
    private final String userAgent;

    public GtfsPollingService(
            HttpClient httpClient,
            HttpTimeouts httpTimeouts,
            GtfsNativeFilter nativeFilter,
            GtfsFeedPollKafkaProducer feedPollProducer,
            MeterRegistry registry,
            @ConfigProperty(name = "gtfsynq.http.accept-encoding", defaultValue = DEFAULT_ACCEPT_ENCODING)
                    String acceptEncoding,
            @ConfigProperty(name = "gtfsynq.http.user-agent", defaultValue = DEFAULT_USER_AGENT) String userAgent) {
        this.httpClient = httpClient;
        this.httpTimeouts = httpTimeouts;
        this.nativeFilter = nativeFilter;
        this.feedPollProducer = feedPollProducer;
        this.registry = registry;
        this.acceptEncoding = acceptEncoding;
        this.userAgent = userAgent;
    }

    /// ETag / Last-Modified of the last successfully parsed response per feed. Kept in memory only:
    /// after a restart the first poll is unconditional.
    private final ConcurrentMap<String, StaticFeedValidators> validators = new ConcurrentHashMap<>();

    public byte[] downloadToBytes(String feedUrl) {
        var startNanos = System.nanoTime();
        log.info("Downloading GTFS feed from {}", feedUrl);

        try {
            var response = httpClient.send(
                    request(feedUrl, StaticFeedValidators.none(), FeedAuth.none()),
                    HttpResponse.BodyHandlers.ofInputStream());

            try (var body = response.body()) {
                var bytes = ContentDecoder.wrap(
                                body,
                                response.headers()
                                        .firstValue("Content-Encoding")
                                        .orElse(null))
                        .readAllBytes();

                log.info(
                        "Downloaded GTFS feed of size {} in {} ms",
                        SizeFormat.humanBytes(bytes.length),
                        (System.nanoTime() - startNanos) / 1_000_000);

                return bytes;
            }
        } catch (IOException e) {
            log.error("I/O error downloading feed from {}", feedUrl, e);
            return new byte[0];
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            log.error("Interrupted while downloading feed from {}", feedUrl, e);
            return new byte[0];
        }
    }

    @WithSpan
    public List<BinaryFeedEntityWithMetadata> pollStream(String feedId, String feedUrl, FeedAuth auth) {
        var startNanos = System.nanoTime();
        log.debug("Polling GTFS feed stream for feed {} from {}", feedId, feedUrl);

        try {
            var validatorKey = feedId + "\0" + feedUrl;
            var known = validators.getOrDefault(validatorKey, StaticFeedValidators.none());
            var response = httpClient.send(request(feedUrl, known, auth), HttpResponse.BodyHandlers.ofInputStream());

            try (var body = response.body()) {
                var statusCode = response.statusCode();

                if (statusCode == 304) {
                    log.info(
                            "Feed {} not modified (etag={}, lastModified={})",
                            feedId,
                            known.etag(),
                            known.lastModified());
                    publishState(feedId, feedUrl, PollStatus.POLL_STATUS_NOT_MODIFIED, 0, null, known);
                    recordPollDuration(feedId, PollStatus.POLL_STATUS_NOT_MODIFIED, startNanos);
                    return List.of();
                }

                if (statusCode == 429) {
                    var retryAfter =
                            response.headers().firstValue("Retry-After").orElse(null);

                    log.warn(
                            "Rate limit hit for {}. Retry-After: {}s",
                            feedId,
                            Optional.ofNullable(retryAfter).orElse("unknown"));

                    publishState(feedId, feedUrl, PollStatus.POLL_STATUS_RATE_LIMITED, 0, null, null);
                    recordPollDuration(feedId, PollStatus.POLL_STATUS_RATE_LIMITED, startNanos);
                    return null;
                }

                if (statusCode < 200 || statusCode >= 300) {
                    log.warn("Unexpected HTTP {} for {}", statusCode, feedId);
                    publishState(feedId, feedUrl, PollStatus.POLL_STATUS_HTTP_ERROR, 0, null, null);
                    recordPollDuration(feedId, PollStatus.POLL_STATUS_HTTP_ERROR, startNanos);
                    return null;
                }

                try {
                    var decoded = ContentDecoder.wrap(
                            body,
                            response.headers().firstValue("Content-Encoding").orElse(null));
                    var metered = new MeteredInputStream(decoded, sha256Digest());
                    var entities = nativeFilter.parseNative(feedId, feedUrl, metered);

                    // Remember validators only after a successful parse so a failure is retried in full.
                    var received = new StaticFeedValidators(
                            response.headers().firstValue("ETag").orElse(null),
                            response.headers().firstValue("Last-Modified").orElse(null));
                    if (received.isEmpty()) {
                        validators.remove(validatorKey);
                    } else {
                        validators.put(validatorKey, received);
                    }
                    publishState(
                            feedId,
                            feedUrl,
                            PollStatus.POLL_STATUS_OK,
                            metered.count(),
                            HexFormat.of().formatHex(metered.digest()),
                            received);
                    recordPollDuration(feedId, PollStatus.POLL_STATUS_OK, startNanos);
                    return entities;
                } finally {
                    log.debug("Processed {} in {} ms", feedId, (System.nanoTime() - startNanos) / 1_000_000);
                }
            }
        } catch (IOException e) {
            log.error("I/O error polling feed {}: {}", feedId, e.getMessage());
            publishState(feedId, feedUrl, PollStatus.POLL_STATUS_ERROR, 0, null, null);
            recordPollDuration(feedId, PollStatus.POLL_STATUS_ERROR, startNanos);
            return null;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            log.error("Interrupted while polling feed {}: {}", feedId, e.getMessage());
            recordPollDuration(feedId, PollStatus.POLL_STATUS_ERROR, startNanos);
            return null;
        } catch (GtfsIngestionException e) {
            log.error("Ingestion error polling feed {}: {}", feedId, e.getMessage());
            publishState(feedId, feedUrl, PollStatus.POLL_STATUS_ERROR, 0, null, null);
            recordPollDuration(feedId, PollStatus.POLL_STATUS_ERROR, startNanos);
            return null;
        } catch (RuntimeException e) {
            log.error("Unexpected error polling feed {}: {}", feedId, e.getMessage(), e);
            publishState(feedId, feedUrl, PollStatus.POLL_STATUS_ERROR, 0, null, null);
            recordPollDuration(feedId, PollStatus.POLL_STATUS_ERROR, startNanos);
            return null;
        }
    }

    /// Records the duration of one realtime poll, tagged by feed and outcome.
    ///
    /// The outcome tag is derived from the {@link PollStatus} enum name with the
    /// {@code POLL_STATUS_} prefix stripped and lowercased, so the timer and the published
    /// poll state can never disagree about what an outcome is called.
    private void recordPollDuration(String feedId, PollStatus status, long startNanos) {
        var outcome = status.name().replace("POLL_STATUS_", "").toLowerCase(Locale.ROOT);
        Timer.builder("gtfs.realtime.poll.duration")
                .description("Time to poll one GTFS-RT feed over HTTP")
                .tags("feed", feedId, "outcome", outcome)
                .publishPercentileHistogram()
                .register(registry)
                .record(System.nanoTime() - startNanos, TimeUnit.NANOSECONDS);
    }

    private void publishState(
            String feedId,
            String feedUrl,
            PollStatus status,
            long sizeBytes,
            String sha256,
            StaticFeedValidators validators) {
        feedPollProducer.publish(FeedKind.FEED_KIND_REALTIME, feedId, feedUrl, status, sizeBytes, sha256, validators);
    }

    private static MessageDigest sha256Digest() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 is not available", e);
        }
    }

    /// Builds the request for one poll. The auth key is applied here only, so the configured
    /// URL — the one logged and published with the poll outcome — never carries the secret.
    private HttpRequest request(String feedUrl, StaticFeedValidators known, FeedAuth auth) {
        var builder = HttpRequest.newBuilder(auth.resolveUri(URI.create(feedUrl)))
                .timeout(Duration.ofMillis(httpTimeouts.readMs()))
                .GET();
        auth.applyHeader(builder);
        if (!userAgent.isBlank()) {
            builder.header("User-Agent", userAgent);
        }
        if (!acceptEncoding.isBlank()) {
            builder.header("Accept-Encoding", acceptEncoding);
        }
        if (known.etag() != null) {
            builder.header("If-None-Match", known.etag());
        }
        if (known.lastModified() != null) {
            builder.header("If-Modified-Since", known.lastModified());
        }
        return builder.build();
    }

    /// Meters the decoded payload as the parser consumes it: SHA-256 digest and byte count for
    /// the poll outcome, computed over exactly the bytes the parser read. Skips are routed
    /// through read() so skipped bytes are metered too.
    private static final class MeteredInputStream extends FilterInputStream {

        private final MessageDigest digest;
        private final byte[] skipBuffer = new byte[8192];
        private long count;

        private MeteredInputStream(InputStream in, MessageDigest digest) {
            super(in);
            this.digest = digest;
        }

        @Override
        public int read() throws IOException {
            var b = super.read();
            if (b >= 0) {
                digest.update((byte) b);
                count++;
            }
            return b;
        }

        @Override
        public int read(byte[] b, int off, int len) throws IOException {
            var n = super.read(b, off, len);
            if (n > 0) {
                digest.update(b, off, n);
                count += n;
            }
            return n;
        }

        @Override
        public long skip(long n) throws IOException {
            var skipped = 0L;
            while (skipped < n) {
                var read = read(skipBuffer, 0, (int) Math.min(skipBuffer.length, n - skipped));
                if (read < 0) {
                    break;
                }
                skipped += read;
            }
            return skipped;
        }

        private long count() {
            return count;
        }

        private byte[] digest() {
            return digest.digest();
        }
    }
}
