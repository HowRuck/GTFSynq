package org.example.gtfsynq.ingest.service;

import static org.assertj.core.api.Assertions.*;

import com.sun.net.httpserver.HttpServer;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import io.smallrye.config.SmallRyeConfigBuilder;
import jakarta.enterprise.inject.Vetoed;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.net.InetSocketAddress;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.HexFormat;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import java.util.zip.GZIPOutputStream;
import org.example.gtfsynq.ingest.adapter.inbound.http.StaticFeedValidators;
import org.example.gtfsynq.ingest.adapter.inbound.protobuf.GtfsNativeFilter;
import org.example.gtfsynq.ingest.adapter.outbound.kafka.GtfsFeedPollKafkaProducer;
import org.example.gtfsynq.ingest.config.FeedAuth;
import org.example.gtfsynq.ingest.config.GtfsProperties;
import org.example.gtfsynq.ingest.config.HttpTimeouts;
import org.example.gtfsynq.ingest.service.metrics.RealtimeFeedMetrics;
import org.example.gtfsynq.shared.observability.LiveUpdateMetrics;
import org.example.gtfsynq.shared.protocol.BinaryFeedEntityWithMetadata;
import org.example.gtfsynq.shared.protocol.FeedKind;
import org.example.gtfsynq.shared.protocol.PollStatus;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class GtfsPollingServiceTest {

    private static final byte[] PAYLOAD = "protobuf-payload".getBytes(StandardCharsets.UTF_8);

    private final AtomicReference<String> receivedAcceptEncoding = new AtomicReference<>();

    private final AtomicReference<String> receivedUserAgent = new AtomicReference<>();

    private RecordingNativeFilter filter;
    private RecordingPollProducer producer;
    private HttpServer server;
    private String baseUrl;

    @BeforeEach
    void startServer() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/feed", exchange -> {
            receivedAcceptEncoding.set(exchange.getRequestHeaders().getFirst("Accept-Encoding"));
            receivedUserAgent.set(exchange.getRequestHeaders().getFirst("User-Agent"));
            var body = new byte[] {1, 2, 3};
            exchange.sendResponseHeaders(200, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        server.createContext("/gzip", exchange -> {
            var body = gzip(PAYLOAD);
            exchange.getResponseHeaders().add("Content-Encoding", "gzip");
            exchange.sendResponseHeaders(200, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        server.createContext("/br", exchange -> {
            exchange.getResponseHeaders().add("Content-Encoding", "br");
            exchange.sendResponseHeaders(200, PAYLOAD.length);
            exchange.getResponseBody().write(PAYLOAD);
            exchange.close();
        });
        server.start();
        baseUrl = "http://127.0.0.1:" + server.getAddress().getPort();
    }

    @AfterEach
    void stopServer() {
        server.stop(0);
    }

    @Test
    void advertisesEverySupportedEncodingByDefault() {
        var service = newService(GtfsPollingService.DEFAULT_ACCEPT_ENCODING);

        var entities = service.pollStream("feed", baseUrl + "/feed", FeedAuth.none());

        assertThat(entities).as("the fake parser accepts any body").isEqualTo(List.of());
        assertThat(receivedAcceptEncoding.get()).isEqualTo("gzip, deflate, identity");
    }

    @Test
    void sendsTheConfiguredAcceptEncoding() {
        var service = newService("br");

        service.pollStream("feed", baseUrl + "/feed", FeedAuth.none());

        assertThat(receivedAcceptEncoding.get()).isEqualTo("br");
    }

    @Test
    void omitsTheHeaderWhenTheConfiguredValueIsBlank() {
        var service = newService(" ");

        service.pollStream("feed", baseUrl + "/feed", FeedAuth.none());

        assertThat(receivedAcceptEncoding.get()).isNull();
    }

    @Test
    void sendsTheConfiguredUserAgent() {
        var service = newService(GtfsPollingService.DEFAULT_ACCEPT_ENCODING, "GTFSynq-Test/1.0");

        service.pollStream("feed", baseUrl + "/feed", FeedAuth.none());

        assertThat(receivedUserAgent.get()).isEqualTo("GTFSynq-Test/1.0");
    }

    @Test
    void fallsBackToTheJdkDefaultUserAgentWhenTheConfiguredValueIsBlank() {
        var service = newService(GtfsPollingService.DEFAULT_ACCEPT_ENCODING, " ");

        service.pollStream("feed", baseUrl + "/feed", FeedAuth.none());

        // Blank omits our header, and the JDK HttpClient injects its own default — which is
        // exactly why the configurable header exists.
        assertThat(receivedUserAgent.get().startsWith("Java-http-client/"))
                .as(() -> "unexpected User-Agent: " + receivedUserAgent.get())
                .isTrue();
    }

    @Test
    void streamsGzipResponsesDirectlyIntoTheParser() throws Exception {
        var service = newService("gzip");

        var entities = service.pollStream("feed", baseUrl + "/gzip", FeedAuth.none());

        assertThat(entities).as("a gzipped response must poll successfully").isNotNull();
        assertThat(filter.parsed)
                .as("the parser must receive the decompressed payload")
                .containsExactly(PAYLOAD);
        assertThat(producer.status).isEqualTo(PollStatus.POLL_STATUS_OK);
        assertThat(producer.sizeBytes)
                .as("the metered size is the decoded payload size")
                .isEqualTo(PAYLOAD.length);
        assertThat(producer.sha256)
                .as("the metered digest is over the decoded payload")
                .isEqualTo(sha256Hex(PAYLOAD));
    }

    @Test
    void failsCleanlyOnUnsupportedContentEncoding() {
        var service = newService("identity");

        var entities = service.pollStream("feed", baseUrl + "/br", FeedAuth.none());

        assertThat(entities)
                .as("an unsupported encoding must fail the poll instead of parsing compressed bytes")
                .isNull();
        assertThat(producer.status).isEqualTo(PollStatus.POLL_STATUS_ERROR);
    }

    private GtfsPollingService newService(String acceptEncoding) {
        return newService(acceptEncoding, GtfsPollingService.DEFAULT_USER_AGENT);
    }

    private GtfsPollingService newService(String acceptEncoding, String userAgent) {
        var httpClient = HttpClient.newBuilder()
                .connectTimeout(Duration.ofMillis(2_000))
                .followRedirects(HttpClient.Redirect.NORMAL)
                .build();
        filter = new RecordingNativeFilter();
        producer = new RecordingPollProducer();
        return new GtfsPollingService(
                httpClient,
                new HttpTimeouts(2_000, 5_000),
                filter,
                producer,
                new SimpleMeterRegistry(),
                acceptEncoding,
                userAgent);
    }

    private static byte[] gzip(byte[] data) throws IOException {
        var out = new ByteArrayOutputStream();
        try (var gz = new GZIPOutputStream(out)) {
            gz.write(data);
        }
        return out.toByteArray();
    }

    private static String sha256Hex(byte[] data) throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(data));
    }

    /// Records the bytes the parser receives.
    /// @Vetoed: the parent is @Singleton, which is @Inherited — without this Arc would
    /// discover the fake as a second bean and the GtfsPollingService injection would be
    /// ambiguous in the @QuarkusTest augmentation.
    @Vetoed
    private static final class RecordingNativeFilter extends GtfsNativeFilter {

        private byte[] parsed;

        private RecordingNativeFilter() {
            super(
                    null,
                    new SimpleMeterRegistry(),
                    new LiveUpdateMetrics(new SimpleMeterRegistry()),
                    new RealtimeFeedMetrics(new SimpleMeterRegistry()),
                    8);
        }

        @Override
        public List<BinaryFeedEntityWithMetadata> parseNative(String feedId, String feedUrl, InputStream is) {
            try {
                parsed = is.readAllBytes();
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
            return List.of();
        }
    }

    /// A config mapping with no sources, so the producer's country lookup finds nothing.
    private static GtfsProperties emptyProps() {
        return new SmallRyeConfigBuilder()
                .withMapping(GtfsProperties.class)
                .build()
                .getConfigMapping(GtfsProperties.class);
    }

    /// Records the published poll outcome.
    private static final class RecordingPollProducer extends GtfsFeedPollKafkaProducer {

        private PollStatus status;
        private long sizeBytes;
        private String sha256;

        private RecordingPollProducer() {
            super(null, "polls", emptyProps());
        }

        @Override
        public void publish(
                FeedKind kind,
                String feedId,
                String sourceUrl,
                PollStatus status,
                long sizeBytes,
                String sha256,
                StaticFeedValidators validators) {
            this.status = status;
            this.sizeBytes = sizeBytes;
            this.sha256 = sha256;
        }
    }
}
