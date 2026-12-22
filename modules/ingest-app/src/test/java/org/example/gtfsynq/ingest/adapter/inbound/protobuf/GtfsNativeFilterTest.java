package org.example.gtfsynq.ingest.adapter.inbound.protobuf;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.google.transit.realtime.GtfsRealtime.FeedEntity;
import com.google.transit.realtime.GtfsRealtime.FeedHeader;
import com.google.transit.realtime.GtfsRealtime.FeedMessage;
import com.google.transit.realtime.GtfsRealtime.Position;
import com.google.transit.realtime.GtfsRealtime.TripDescriptor;
import com.google.transit.realtime.GtfsRealtime.TripUpdate;
import com.google.transit.realtime.GtfsRealtime.TripUpdate.StopTimeUpdate;
import com.google.transit.realtime.GtfsRealtime.VehiclePosition;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.io.ByteArrayInputStream;
import java.nio.file.Path;
import java.util.Locale;
import org.example.gtfsynq.ingest.service.metrics.RealtimeFeedMetrics;
import org.example.gtfsynq.shared.observability.LiveUpdateMetrics;
import org.example.gtfsynq.shared.observability.LiveUpdateMetrics.Kind;
import org.example.gtfsynq.shared.observability.LiveUpdateMetrics.Stage;
import org.example.gtfsynq.shared.persistence.OffHeapFileScribe;
import org.example.gtfsynq.shared.protocol.offheap.OffHeapHashStore;
import org.example.gtfsynq.shared.protocol.offheap.OffHeapLongTable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// Covers the live update counts on either side of the stream deduplication: every trip update
/// read off the wire counts as raw, and only the ones that survive the off-heap store count as
/// after_stream.
class GtfsNativeFilterTest {

    private static final String FEED = "hsl";

    @TempDir
    Path directory;

    private OffHeapHashStore store;

    private SimpleMeterRegistry registry;

    private GtfsNativeFilter filter;

    @BeforeEach
    void setUp() {
        store = new OffHeapHashStore(new OffHeapLongTable(
                new OffHeapFileScribe(directory.resolve("state.bin").toString())));
        store.init();
        registry = new SimpleMeterRegistry();
        filter = new GtfsNativeFilter(
                store, registry, new LiveUpdateMetrics(registry), new RealtimeFeedMetrics(registry), 8);
    }

    @AfterEach
    void tearDown() {
        store.close();
    }

    @Test
    void countsRawAndSurvivingUpdatesAcrossTheStreamDedup() throws Exception {
        var update = tripUpdate("entity-1", "trip-1", 2);
        // The same entity twice: the second copy is a stream duplicate.
        var changed = filter.parseNative(FEED, "http://localhost/feed", new ByteArrayInputStream(feed(update, update)));

        assertEquals(1, changed.size(), "the second copy of the same entity is a stream duplicate");
        assertEquals(2.0, count(Kind.TRIP_UPDATE, Stage.RAW));
        assertEquals(4.0, count(Kind.STOP_TIME_UPDATE, Stage.RAW));
        assertEquals(1.0, count(Kind.TRIP_UPDATE, Stage.AFTER_STREAM));
        assertEquals(2.0, count(Kind.STOP_TIME_UPDATE, Stage.AFTER_STREAM));
    }

    @Test
    void countsOnlyTripUpdates() throws Exception {
        var position = FeedEntity.newBuilder()
                .setId("entity-1")
                .setVehicle(VehiclePosition.newBuilder()
                        .setTrip(TripDescriptor.newBuilder().setTripId("trip-1").build())
                        .setPosition(Position.newBuilder()
                                .setLatitude(60.0f)
                                .setLongitude(24.0f)
                                .build())
                        .build())
                .build();

        var changed = filter.parseNative(FEED, "http://localhost/feed", new ByteArrayInputStream(feed(position)));

        assertEquals(1, changed.size(), "a vehicle position still flows through to Kafka");
        assertEquals(0.0, count(Kind.TRIP_UPDATE, Stage.RAW), "no live update series is registered for it");
        assertEquals(0.0, count(Kind.TRIP_UPDATE, Stage.AFTER_STREAM));
    }

    private double count(Kind kind, Stage stage) {
        var counter = registry.find("gtfs.live.updates")
                .tag("feed", FEED)
                .tag("kind", kind.name().toLowerCase(Locale.ROOT))
                .tag("stage", stage.name().toLowerCase(Locale.ROOT))
                .counter();
        return counter == null ? 0.0 : counter.count();
    }

    private static FeedEntity tripUpdate(String entityId, String tripId, int stopCount) {
        var update = TripUpdate.newBuilder()
                .setTrip(TripDescriptor.newBuilder()
                        .setTripId(tripId)
                        .setStartDate("20261101")
                        .build());
        for (var sequence = 1; sequence <= stopCount; sequence++) {
            update.addStopTimeUpdate(StopTimeUpdate.newBuilder()
                    .setStopSequence(sequence)
                    .setStopId("stop-" + sequence)
                    .build());
        }
        return FeedEntity.newBuilder()
                .setId(entityId)
                .setTripUpdate(update.build())
                .build();
    }

    private static byte[] feed(FeedEntity... entities) {
        var message = FeedMessage.newBuilder()
                .setHeader(FeedHeader.newBuilder().setGtfsRealtimeVersion("2.0").build());
        for (var entity : entities) {
            message.addEntity(entity);
        }
        return message.build().toByteArray();
    }
}
