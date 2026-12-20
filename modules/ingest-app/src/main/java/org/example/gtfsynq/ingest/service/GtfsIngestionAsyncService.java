package org.example.gtfsynq.ingest.service;

import io.opentelemetry.context.Context;
import io.opentelemetry.instrumentation.annotations.WithSpan;
import io.quarkus.runtime.ShutdownEvent;
import jakarta.enterprise.event.Observes;
import jakarta.inject.Singleton;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.example.gtfsynq.ingest.adapter.outbound.kafka.GtfsKafkaProducer;
import org.example.gtfsynq.ingest.config.FeedAuth;
import org.example.gtfsynq.shared.util.GracefulShutdown;

@Singleton
@Slf4j
@RequiredArgsConstructor
public class GtfsIngestionAsyncService {

    private final GtfsPollingService gtfsPollingService;
    private final GtfsKafkaProducer gtfsKafkaProducer;

    private final ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor();

    public CompletableFuture<Void> processFeedUrlAsync(String feedId, String feedUrl, FeedAuth auth) {
        // Carry the caller's span (the poll cycle) onto the virtual thread; otherwise
        // the task would start an unrelated root trace.
        var context = Context.current();
        return CompletableFuture.runAsync(context.wrap(() -> processFeed(feedId, feedUrl, auth)), executor);
    }

    @WithSpan
    void processFeed(String feedId, String feedUrl, FeedAuth auth) {
        try {
            var entities = gtfsPollingService.pollStream(feedId, feedUrl, auth);

            if (entities == null || entities.isEmpty()) {
                return;
            }
            gtfsKafkaProducer.sendTripUpdates(feedId, entities);
        } catch (Exception e) {
            log.error("Unexpected error processing feed {} ({})", feedId, feedUrl, e);
        }
    }

    void shutdown(@Observes ShutdownEvent event) {
        GracefulShutdown.shutdown(executor);
    }
}
