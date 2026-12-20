package org.example.gtfsynq.ingest.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import io.smallrye.config.SmallRyeConfigBuilder;
import jakarta.enterprise.inject.Vetoed;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;
import org.example.gtfsynq.ingest.config.FeedAuth;
import org.example.gtfsynq.ingest.config.GtfsProperties;
import org.example.gtfsynq.ingest.config.S3StorageProperties;
import org.example.gtfsynq.ingest.service.GtfsStaticIngestionService.StaticFeed;
import org.example.gtfsynq.ingest.service.metrics.StaticFeedMetrics;
import org.junit.jupiter.api.Test;

class GtfsStaticIngestionServiceTest {

    /// Fake async service: records the feeds submitted; the first call returns a future the
    /// test controls, so the test can prove no second download starts while it is running.
    /// @Vetoed: the parent is @Singleton, which is @Inherited — without this Arc would
    /// discover the fake as a second bean and the constructor injection would be ambiguous.
    @Vetoed
    private static final class ControlledAsyncService extends GtfsStaticIngestionAsyncService {

        private final List<String> calls = new ArrayList<>();
        private final CountDownLatch firstStarted = new CountDownLatch(1);
        private final CompletableFuture<Void> firstResult = new CompletableFuture<>();

        private ControlledAsyncService() {
            super(null, null, null, null, null, null, null);
        }

        @Override
        public CompletableFuture<Void> ingestAsync(String feedId, String sourceUrl, FeedAuth auth) {
            calls.add(feedId);
            if (calls.size() == 1) {
                firstStarted.countDown();
                return firstResult;
            }
            return CompletableFuture.completedFuture(null);
        }
    }

    @Test
    void dueFeedsRespectsPerFeedIntervals() {
        var service = newService(new ControlledAsyncService());
        var feeds = service.staticFeeds();
        assertEquals(2, feeds.size());

        // Never polled: both feeds are due immediately.
        assertEquals(Set.of("alpha", "beta"), ids(service.dueFeeds(feeds, Instant.now())));

        var polledAt = Instant.now();
        service.markPolled("alpha", polledAt);
        service.markPolled("beta", polledAt);

        // alpha polls every 300s, beta every 600s; due exactly when the interval has elapsed.
        assertEquals(Set.of(), ids(service.dueFeeds(feeds, polledAt.plusSeconds(299))));
        assertEquals(Set.of("alpha"), ids(service.dueFeeds(feeds, polledAt.plusSeconds(300))));
        assertEquals(Set.of("alpha"), ids(service.dueFeeds(feeds, polledAt.plusSeconds(599))));
        assertEquals(Set.of("alpha", "beta"), ids(service.dueFeeds(feeds, polledAt.plusSeconds(600))));
    }

    @Test
    void processRunsDueFeedsSequentially() throws Exception {
        var async = new ControlledAsyncService();
        var service = newService(async);

        var thread = new Thread(service::process);
        thread.start();

        assertTrue(async.firstStarted.await(5, TimeUnit.SECONDS), "the first feed must start");
        assertEquals(1, async.calls.size(), "no second download may start while the first is running");

        async.firstResult.complete(null);
        thread.join(5000);

        assertEquals(2, async.calls.size(), "the second feed follows only after the first completed");
    }

    @Test
    void processSkipsWhenPollingIsDisabled() {
        var async = new ControlledAsyncService();
        var service = new GtfsStaticIngestionService(
                properties(), async, new StaticFeedMetrics(new SimpleMeterRegistry()), storage(true), false);

        service.process();

        assertTrue(async.calls.isEmpty(), "a disabled static polling must not submit any feed");
    }

    private static GtfsStaticIngestionService newService(GtfsStaticIngestionAsyncService async) {
        return new GtfsStaticIngestionService(
                properties(), async, new StaticFeedMetrics(new SimpleMeterRegistry()), storage(true), true);
    }

    private static Set<String> ids(List<StaticFeed> feeds) {
        return feeds.stream().map(StaticFeed::feedId).collect(Collectors.toSet());
    }

    private static GtfsProperties properties() {
        var builder = new SmallRyeConfigBuilder().withMapping(GtfsProperties.class);
        var values = List.of(
                "gtfs.sources.alpha.static-config.url", "https://a.example/gtfs.zip",
                "gtfs.sources.alpha.static-config.poll-interval-seconds", "300",
                "gtfs.sources.beta.static-config.url", "https://b.example/gtfs.zip",
                "gtfs.sources.beta.static-config.poll-interval-seconds", "600");
        for (var i = 0; i < values.size(); i += 2) {
            builder.withDefaultValue(values.get(i), values.get(i + 1));
        }
        return builder.build().getConfigMapping(GtfsProperties.class);
    }

    private static S3StorageProperties storage(boolean enabled) {
        return new SmallRyeConfigBuilder()
                .withMapping(S3StorageProperties.class)
                .withDefaultValue("gtfsynq.storage.s3.enabled", Boolean.toString(enabled))
                .build()
                .getConfigMapping(S3StorageProperties.class);
    }
}
