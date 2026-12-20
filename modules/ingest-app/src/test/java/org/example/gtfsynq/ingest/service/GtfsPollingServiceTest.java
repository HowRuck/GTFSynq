package org.example.gtfsynq.ingest.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import com.sun.net.httpserver.HttpServer;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import jakarta.enterprise.inject.Vetoed;
import java.io.IOException;
import java.io.InputStream;
import java.net.InetSocketAddress;
import java.net.http.HttpClient;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import org.example.gtfsynq.ingest.adapter.inbound.http.StaticFeedValidators;
import org.example.gtfsynq.ingest.adapter.inbound.protobuf.GtfsNativeFilter;
import org.example.gtfsynq.ingest.adapter.outbound.kafka.GtfsFeedPollKafkaProducer;
import org.example.gtfsynq.ingest.config.FeedAuth;
import org.example.gtfsynq.ingest.config.HttpTimeouts;
import org.example.gtfsynq.shared.protocol.BinaryFeedEntityWithMetadata;
import org.example.gtfsynq.shared.protocol.FeedKind;
import org.example.gtfsynq.shared.protocol.PollStatus;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class GtfsPollingServiceTest {

    private final AtomicReference<String> receivedAcceptEncoding = new AtomicReference<>();

    private HttpServer server;
    private String baseUrl;

    @BeforeEach
    void startServer() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/feed", exchange -> {
            receivedAcceptEncoding.set(exchange.getRequestHeaders().getFirst("Accept-Encoding"));
            var body = new byte[] {1, 2, 3};
            exchange.sendResponseHeaders(200, body.length);
            exchange.getResponseBody().write(body);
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
    void requestsUncompressedResponsesByDefault() {
        var service = newService("identity");

        var entities = service.pollStream("feed", baseUrl + "/feed", FeedAuth.none());

        assertEquals(List.of(), entities, "the fake parser accepts any body");
        assertEquals("identity", receivedAcceptEncoding.get());
    }

    @Test
    void sendsTheConfiguredAcceptEncoding() {
        var service = newService("br");

        service.pollStream("feed", baseUrl + "/feed", FeedAuth.none());

        assertEquals("br", receivedAcceptEncoding.get());
    }

    @Test
    void omitsTheHeaderWhenTheConfiguredValueIsBlank() {
        var service = newService(" ");

        service.pollStream("feed", baseUrl + "/feed", FeedAuth.none());

        assertNull(receivedAcceptEncoding.get());
    }

    private GtfsPollingService newService(String acceptEncoding) {
        var httpClient = HttpClient.newBuilder()
                .connectTimeout(Duration.ofMillis(2_000))
                .followRedirects(HttpClient.Redirect.NORMAL)
                .build();
        return new GtfsPollingService(
                httpClient,
                new HttpTimeouts(2_000, 5_000),
                new NoopNativeFilter(),
                new NoopPollProducer(),
                acceptEncoding);
    }

    /// Parses nothing; the poll path only needs a parser that accepts the test body.
    /// @Vetoed: the parent is @Singleton, which is @Inherited — without this Arc would
    /// discover the fake as a second bean and the GtfsPollingService injection would be
    /// ambiguous in the @QuarkusTest augmentation.
    @Vetoed
    private static final class NoopNativeFilter extends GtfsNativeFilter {

        private NoopNativeFilter() {
            super(null, new SimpleMeterRegistry(), 8);
        }

        @Override
        public List<BinaryFeedEntityWithMetadata> parseNative(String feedId, String feedUrl, InputStream is) {
            return List.of();
        }
    }

    /// Publishes nothing; poll outcomes are irrelevant to these tests.
    private static final class NoopPollProducer extends GtfsFeedPollKafkaProducer {

        private NoopPollProducer() {
            super(null, "polls");
        }

        @Override
        public void publish(
                FeedKind kind,
                String feedId,
                String sourceUrl,
                PollStatus status,
                long sizeBytes,
                String sha256,
                StaticFeedValidators validators) {}
    }
}
