package org.example.gtfsynq.ingest.adapter.inbound.http;

import static org.assertj.core.api.Assertions.*;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.security.MessageDigest;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.HexFormat;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;
import java.util.zip.GZIPOutputStream;
import org.example.gtfsynq.ingest.config.FeedAuth;
import org.example.gtfsynq.ingest.config.HttpTimeouts;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class GtfsStaticFeedDownloaderTest {

    private static final byte[] ARCHIVE = "fake-gtfs-archive".getBytes(StandardCharsets.UTF_8);

    private static final String ETAG = "\"revision-1\"";

    private static final String LAST_MODIFIED = "Mon, 12 Oct 2026 10:15:00 GMT";

    private final AtomicReference<String> receivedIfNoneMatch = new AtomicReference<>();

    private final AtomicReference<String> receivedIfModifiedSince = new AtomicReference<>();

    private final AtomicReference<String> receivedApiKeyHeader = new AtomicReference<>();

    private final AtomicReference<String> receivedAuthorizationHeader = new AtomicReference<>();

    private final AtomicReference<String> receivedAcceptEncoding = new AtomicReference<>();

    private final AtomicReference<String> receivedUserAgent = new AtomicReference<>();

    private final AtomicReference<String> receivedQuery = new AtomicReference<>();

    private HttpServer server;

    private GtfsStaticFeedDownloader downloader;

    private String baseUrl;

    @BeforeEach
    void startServer() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/feed", this::handleFeed);
        server.createContext("/plain", exchange -> {
            exchange.sendResponseHeaders(200, ARCHIVE.length);
            exchange.getResponseBody().write(ARCHIVE);
            exchange.close();
        });
        server.createContext("/gzip", exchange -> {
            var compressed = gzip(ARCHIVE);
            exchange.getResponseHeaders().add("Content-Encoding", "gzip");
            exchange.sendResponseHeaders(200, compressed.length);
            exchange.getResponseBody().write(compressed);
            exchange.close();
        });
        server.createContext("/empty", this::handleEmpty);
        server.createContext("/error", exchange -> {
            exchange.sendResponseHeaders(500, -1);
            exchange.close();
        });
        server.createContext("/not-modified", exchange -> {
            exchange.getResponseHeaders().add("ETag", ETAG);
            exchange.sendResponseHeaders(304, -1);
            exchange.close();
        });
        server.createContext("/rate-limited", exchange -> {
            exchange.getResponseHeaders().add("Retry-After", "120");
            exchange.sendResponseHeaders(429, -1);
            exchange.close();
        });
        server.start();

        var httpClient = HttpClient.newBuilder()
                .connectTimeout(Duration.ofMillis(2_000))
                .followRedirects(HttpClient.Redirect.NORMAL)
                .build();

        downloader = new GtfsStaticFeedDownloader(
                httpClient,
                new HttpTimeouts(2_000, 5_000),
                ContentDecoder.ACCEPT_ENCODING_DEFAULT,
                GtfsStaticFeedDownloader.DEFAULT_USER_AGENT);
        baseUrl = "http://127.0.0.1:" + server.getAddress().getPort();
    }

    @AfterEach
    void stopServer() {
        server.stop(0);
    }

    @Test
    void capturesValidatorsFromFirstResponse() throws Exception {
        var download = downloader.download("gtfs-test", baseUrl + "/feed", StaticFeedValidators.none());

        assertThat(download).isInstanceOf(StaticFeedDownload.Downloaded.class);
        var downloaded = (StaticFeedDownload.Downloaded) download;
        var feed = downloaded.feed();

        try {
            assertThat(feed.sizeBytes()).isEqualTo(ARCHIVE.length);
            assertThat(feed.sha256()).isEqualTo(sha256(ARCHIVE));
            assertThat(feed.validators().etag()).isEqualTo(ETAG);
            assertThat(feed.validators().lastModified()).isEqualTo(LAST_MODIFIED);
            assertThat(feed.file()).isNotNull();
            assertThat(Files.exists(feed.file())).isTrue();
        } finally {
            downloader.discard(feed);
        }

        assertThat(receivedIfNoneMatch.get()).isNull();
        assertThat(receivedIfModifiedSince.get()).isNull();
        assertThat(receivedAcceptEncoding.get()).isEqualTo(ContentDecoder.ACCEPT_ENCODING_DEFAULT);
        assertThat(receivedUserAgent.get()).isEqualTo(GtfsStaticFeedDownloader.DEFAULT_USER_AGENT);
    }

    @Test
    void decodesAnArchiveTheOriginCompressedAnyway() throws Exception {
        var download = downloader.download("gtfs-test", baseUrl + "/gzip", StaticFeedValidators.none());

        assertThat(download).isInstanceOf(StaticFeedDownload.Downloaded.class);
        var downloaded = (StaticFeedDownload.Downloaded) download;
        var feed = downloaded.feed();

        try {
            // The digest and size cover the decoded archive, not the compressed transfer bytes.
            assertThat(feed.sizeBytes()).isEqualTo(ARCHIVE.length);
            assertThat(feed.sha256()).isEqualTo(sha256(ARCHIVE));
            assertThat(Files.size(feed.file())).isEqualTo(ARCHIVE.length);
        } finally {
            downloader.discard(feed);
        }
    }

    @Test
    void sendsConditionalHeadersAndHandlesNotModified() throws Exception {
        var known = new StaticFeedValidators(ETAG, LAST_MODIFIED);

        var download = downloader.download("gtfs-test", baseUrl + "/feed", known);

        assertThat(download).isInstanceOf(StaticFeedDownload.NotModified.class);
        var notModified = (StaticFeedDownload.NotModified) download;

        assertThat(receivedIfNoneMatch.get()).isEqualTo(ETAG);
        assertThat(receivedIfModifiedSince.get()).isEqualTo(LAST_MODIFIED);
        assertThat(notModified.validators().etag()).isEqualTo(ETAG);
        assertThat(notModified.validators().lastModified()).isEqualTo(LAST_MODIFIED);
    }

    @Test
    void keepsKnownValidatorsWhenNotModifiedOmitsThem() {
        var download = downloader.download(
                "gtfs-test", baseUrl + "/not-modified", new StaticFeedValidators(null, LAST_MODIFIED));

        assertThat(download).isInstanceOf(StaticFeedDownload.NotModified.class);
        var notModified = (StaticFeedDownload.NotModified) download;

        // The response refreshed the ETag but omitted Last-Modified, so the known date stays.
        assertThat(notModified.validators().etag()).isEqualTo(ETAG);
        assertThat(notModified.validators().lastModified()).isEqualTo(LAST_MODIFIED);
    }

    @Test
    void dropsValidatorsTheOriginDidNotRepeatOnAFullResponse() throws Exception {
        var download = downloader.download(
                "gtfs-test",
                baseUrl + "/plain",
                new StaticFeedValidators("\"stale\"", "Tue, 13 Oct 2026 10:15:00 GMT"));

        assertThat(download).isInstanceOf(StaticFeedDownload.Downloaded.class);
        var downloaded = (StaticFeedDownload.Downloaded) download;

        try {
            // The server answered 200 without validators, so there is nothing to revalidate
            // against on the next poll.
            assertThat(downloaded.feed().validators().isEmpty()).isTrue();
        } finally {
            downloader.discard(downloaded.feed());
        }
    }

    @Test
    void rejectsNonSuccessResponses() {
        assertThatThrownBy(() -> downloader.download("gtfs-test", baseUrl + "/error", StaticFeedValidators.none()))
                .isInstanceOf(StaticFeedDownloadException.class);
    }

    @Test
    void reportsRateLimitingWithTheRequestedDelay() {
        var limited = catchThrowableOfType(
                StaticFeedRateLimitedException.class,
                () -> downloader.download("gtfs-test", baseUrl + "/rate-limited", StaticFeedValidators.none()));
        assertThat(limited).isNotNull();

        assertThat(limited.retryAfter()).isEqualTo(Duration.ofSeconds(120));
    }

    @Test
    void parsesRetryAfterAsSecondsOrHttpDate() {
        assertThat(GtfsStaticFeedDownloader.parseRetryAfter("120")).isEqualTo(Duration.ofSeconds(120));
        assertThat(GtfsStaticFeedDownloader.parseRetryAfter("-5")).isEqualTo(Duration.ZERO);
        assertThat(GtfsStaticFeedDownloader.parseRetryAfter(null)).isNull();
        assertThat(GtfsStaticFeedDownloader.parseRetryAfter("")).isNull();
        assertThat(GtfsStaticFeedDownloader.parseRetryAfter("soon")).isNull();

        var at = OffsetDateTime.now(ZoneOffset.UTC).plusSeconds(90).format(DateTimeFormatter.RFC_1123_DATE_TIME);
        var parsed = GtfsStaticFeedDownloader.parseRetryAfter(at);
        assertThat(parsed).isNotNull();
        assertThat(parsed.toSeconds() >= 80 && parsed.toSeconds() <= 90)
                .as(() -> "parsed " + parsed)
                .isTrue();
    }

    @Test
    void rejectsEmptyArchives() {
        assertThatThrownBy(() -> downloader.download("gtfs-test", baseUrl + "/empty", StaticFeedValidators.none()))
                .isInstanceOf(StaticFeedDownloadException.class);
    }

    @Test
    void unconditionalDownloadRejectsAnUnexpectedNotModified() {
        assertThatThrownBy(() -> downloader.download("gtfs-test", baseUrl + "/not-modified"))
                .isInstanceOf(StaticFeedDownloadException.class);
    }

    @Test
    void sendsTheApiKeyAsAHeaderWhenHeaderAuthIsConfigured() throws Exception {
        var auth = new FeedAuth(Optional.of("X-Api-Key"), Optional.empty(), Optional.empty(), Optional.of("secret"));

        var download = downloader.download("gtfs-test", baseUrl + "/feed", StaticFeedValidators.none(), auth);

        assertThat(download).isInstanceOf(StaticFeedDownload.Downloaded.class);
        var downloaded = (StaticFeedDownload.Downloaded) download;
        try {
            assertThat(receivedApiKeyHeader.get()).isEqualTo("secret");
            assertThat(receivedQuery.get())
                    .as("header auth must not touch the URL")
                    .isNull();
        } finally {
            downloader.discard(downloaded.feed());
        }
    }

    @Test
    void sendsTheApiKeyWithItsSchemeWhenHeaderAuthHasOne() throws Exception {
        var auth = new FeedAuth(
                Optional.of("Authorization"), Optional.of("Bearer"), Optional.empty(), Optional.of("secret"));

        var download = downloader.download("gtfs-test", baseUrl + "/feed", StaticFeedValidators.none(), auth);

        assertThat(download).isInstanceOf(StaticFeedDownload.Downloaded.class);
        var downloaded = (StaticFeedDownload.Downloaded) download;
        try {
            assertThat(receivedAuthorizationHeader.get()).isEqualTo("Bearer secret");
            assertThat(receivedQuery.get())
                    .as("header auth must not touch the URL")
                    .isNull();
        } finally {
            downloader.discard(downloaded.feed());
        }
    }

    @Test
    void sendsTheApiKeyAsAQueryParameterWhenQueryParameterAuthIsConfigured() throws Exception {
        var auth = new FeedAuth(Optional.empty(), Optional.empty(), Optional.of("key"), Optional.of("secret"));

        var download = downloader.download("gtfs-test", baseUrl + "/feed", StaticFeedValidators.none(), auth);

        assertThat(download).isInstanceOf(StaticFeedDownload.Downloaded.class);
        var downloaded = (StaticFeedDownload.Downloaded) download;
        try {
            assertThat(receivedQuery.get()).isEqualTo("key=secret");
            assertThat(receivedApiKeyHeader.get())
                    .as("query-parameter auth must not add a header")
                    .isNull();
        } finally {
            downloader.discard(downloaded.feed());
        }
    }

    private void handleFeed(HttpExchange exchange) throws IOException {
        receivedIfNoneMatch.set(exchange.getRequestHeaders().getFirst("If-None-Match"));
        receivedIfModifiedSince.set(exchange.getRequestHeaders().getFirst("If-Modified-Since"));
        receivedApiKeyHeader.set(exchange.getRequestHeaders().getFirst("X-Api-Key"));
        receivedAuthorizationHeader.set(exchange.getRequestHeaders().getFirst("Authorization"));
        receivedAcceptEncoding.set(exchange.getRequestHeaders().getFirst("Accept-Encoding"));
        receivedUserAgent.set(exchange.getRequestHeaders().getFirst("User-Agent"));
        receivedQuery.set(exchange.getRequestURI().getRawQuery());

        if (ETAG.equals(receivedIfNoneMatch.get())) {
            exchange.getResponseHeaders().add("ETag", ETAG);
            exchange.sendResponseHeaders(304, -1);
            exchange.close();
            return;
        }

        exchange.getResponseHeaders().add("ETag", ETAG);
        exchange.getResponseHeaders().add("Last-Modified", LAST_MODIFIED);
        exchange.sendResponseHeaders(200, ARCHIVE.length);
        exchange.getResponseBody().write(ARCHIVE);
        exchange.close();
    }

    private void handleEmpty(HttpExchange exchange) throws IOException {
        exchange.sendResponseHeaders(200, 0);
        exchange.close();
    }

    private static String sha256(byte[] bytes) throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
    }

    private static byte[] gzip(byte[] bytes) throws IOException {
        var out = new ByteArrayOutputStream();
        try (var gzip = new GZIPOutputStream(out)) {
            gzip.write(bytes);
        }
        return out.toByteArray();
    }
}
