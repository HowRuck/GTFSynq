package org.example.gtfsynq.ingest.service;

import com.google.protobuf.InvalidProtocolBufferException;
import io.opentelemetry.instrumentation.annotations.WithSpan;
import jakarta.enterprise.context.ApplicationScoped;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.util.HexFormat;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import lombok.extern.slf4j.Slf4j;
import org.eclipse.microprofile.config.inject.ConfigProperty;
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

/// Polls realtime GTFS feeds over HTTP and parses the protobuf payloads.
///
/// Requests carry an `Accept-Encoding` header from `gtfsynq.http.accept-encoding` (default
/// `identity`): the native parser streams raw protobuf bytes and the JDK HttpClient never
/// decompresses responses, so an encoded body would not parse. A server that answers with a
/// Content-Encoding anyway is logged.
@ApplicationScoped
@Slf4j
public class GtfsPollingService {

    private static final int MAX_ATTEMPTS = 2;
    private final HttpClient httpClient;
    private final HttpTimeouts httpTimeouts;
    private final GtfsNativeFilter nativeFilter;
    private final GtfsFeedPollKafkaProducer feedPollProducer;
    private final String acceptEncoding;

    public GtfsPollingService(
            HttpClient httpClient,
            HttpTimeouts httpTimeouts,
            GtfsNativeFilter nativeFilter,
            GtfsFeedPollKafkaProducer feedPollProducer,
            @ConfigProperty(name = "gtfsynq.http.accept-encoding", defaultValue = "identity") String acceptEncoding) {
        this.httpClient = httpClient;
        this.httpTimeouts = httpTimeouts;
        this.nativeFilter = nativeFilter;
        this.feedPollProducer = feedPollProducer;
        this.acceptEncoding = acceptEncoding;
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
                    HttpResponse.BodyHandlers.ofByteArray());

            var bytes = response.body();

            var safeBytes = Objects.requireNonNullElse(bytes, new byte[0]);

            log.info(
                    "Downloaded GTFS feed of size {} in {} ms",
                    SizeFormat.humanBytes(safeBytes.length),
                    (System.nanoTime() - startNanos) / 1_000_000);

            return safeBytes;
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
            var response = httpClient.send(request(feedUrl, known, auth), HttpResponse.BodyHandlers.ofByteArray());
            var statusCode = response.statusCode();
            warnIfEncoded(feedId, response);

            if (statusCode == 304) {
                log.info("Feed {} not modified (etag={}, lastModified={})", feedId, known.etag(), known.lastModified());
                publishState(feedId, feedUrl, PollStatus.POLL_STATUS_NOT_MODIFIED, null, known);
                return List.of();
            }

            if (statusCode == 429) {
                var retryAfter = response.headers().firstValue("Retry-After").orElse(null);

                log.warn(
                        "Rate limit hit for {}. Retry-After: {}s",
                        feedId,
                        Optional.ofNullable(retryAfter).orElse("unknown"));

                publishState(feedId, feedUrl, PollStatus.POLL_STATUS_RATE_LIMITED, null, null);
                return null;
            }

            if (statusCode < 200 || statusCode >= 300) {
                log.warn("Unexpected HTTP {} for {}", statusCode, feedId);
                publishState(feedId, feedUrl, PollStatus.POLL_STATUS_HTTP_ERROR, null, null);
                return null;
            }

            try {
                var feedBytes = response.body();
                var entities = parseWithRetry(feedId, feedUrl, feedBytes);
                // Remember validators only after a successful parse so a failure is retried in full.
                var received = new StaticFeedValidators(
                        response.headers().firstValue("ETag").orElse(null),
                        response.headers().firstValue("Last-Modified").orElse(null));
                if (received.isEmpty()) {
                    validators.remove(validatorKey);
                } else {
                    validators.put(validatorKey, received);
                }
                publishState(feedId, feedUrl, PollStatus.POLL_STATUS_OK, feedBytes, received);
                return entities;
            } finally {
                log.debug("Processed {} in {} ms", feedId, (System.nanoTime() - startNanos) / 1_000_000);
            }
        } catch (IOException e) {
            log.error("I/O error polling feed {}: {}", feedId, e.getMessage());
            publishState(feedId, feedUrl, PollStatus.POLL_STATUS_ERROR, null, null);
            return null;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            log.error("Interrupted while polling feed {}: {}", feedId, e.getMessage());
            return null;
        } catch (GtfsIngestionException e) {
            log.error("Ingestion error polling feed {}: {}", feedId, e.getMessage());
            publishState(feedId, feedUrl, PollStatus.POLL_STATUS_ERROR, null, null);
            return null;
        } catch (RuntimeException e) {
            log.error("Unexpected error polling feed {}: {}", feedId, e.getMessage(), e);
            publishState(feedId, feedUrl, PollStatus.POLL_STATUS_ERROR, null, null);
            return null;
        }
    }

    private void publishState(
            String feedId, String feedUrl, PollStatus status, byte[] body, StaticFeedValidators validators) {
        var sha256 =
                body == null ? null : HexFormat.of().formatHex(sha256Digest().digest(body));
        feedPollProducer.publish(
                FeedKind.FEED_KIND_REALTIME,
                feedId,
                feedUrl,
                status,
                body == null ? 0 : body.length,
                sha256,
                validators);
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

    /// Logs when a server answers with a content encoding despite the Accept-Encoding request:
    /// the native parser reads raw protobuf bytes and the JDK client does not decompress, so
    /// such a body will not parse.
    private void warnIfEncoded(String feedId, HttpResponse<?> response) {
        var encoding = response.headers().firstValue("Content-Encoding").orElse(null);
        if (encoding != null && !encoding.isBlank() && !"identity".equalsIgnoreCase(encoding)) {
            log.warn(
                    "Feed {} responded with Content-Encoding: {} despite Accept-Encoding: {}; the payload will likely"
                            + " not parse",
                    feedId,
                    encoding,
                    acceptEncoding);
        }
    }

    private List<BinaryFeedEntityWithMetadata> parseWithRetry(String id, String url, byte[] data)
            throws InvalidProtocolBufferException {

        InvalidProtocolBufferException lastError = null;

        for (var attempt = 1; attempt <= MAX_ATTEMPTS; attempt++) {
            try (var is = new ByteArrayInputStream(data)) {
                return nativeFilter.parseNative(id, url, is);
            } catch (InvalidProtocolBufferException e) {
                lastError = e;
                log.warn("Parsing attempt {} failed for {}: {}", attempt, id, e.getMessage());
            } catch (IOException e) {
                throw new GtfsIngestionException("Stream closure error", e);
            }
        }

        throw Objects.requireNonNull(lastError, "Retry loop finished without capturing error");
    }
}
