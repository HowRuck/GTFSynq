package org.example.gtfsynq.ingest.adapter.inbound.protobuf;

import com.google.protobuf.CodedInputStream;
import com.google.protobuf.WireFormat;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import jakarta.inject.Singleton;
import java.io.BufferedInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import lombok.extern.slf4j.Slf4j;
import net.openhft.hashing.LongHashFunction;
import org.eclipse.microprofile.config.inject.ConfigProperty;
import org.example.gtfsynq.ingest.service.metrics.RealtimeFeedMetrics;
import org.example.gtfsynq.shared.observability.LiveUpdateMetrics;
import org.example.gtfsynq.shared.observability.LiveUpdateMetrics.Kind;
import org.example.gtfsynq.shared.observability.LiveUpdateMetrics.Stage;
import org.example.gtfsynq.shared.protocol.BinaryFeedEntityWithMetadata;
import org.example.gtfsynq.shared.protocol.offheap.OffHeapHashStore;
import org.example.gtfsynq.shared.protocol.offheap.OffHeapLongTable;
import org.example.gtfsynq.shared.util.SizeFormat;

/// A filter that parses native GTFS feeds from input streams
@Singleton
@Slf4j
public class GtfsNativeFilter {

    private final OffHeapHashStore stateStore;
    private final LiveUpdateMetrics liveMetrics;
    private final RealtimeFeedMetrics realtimeFeedMetrics;
    private final Counter skippedInvalidCounter;
    private final int readBufferSizeMb;

    public GtfsNativeFilter(
            OffHeapHashStore stateStore,
            MeterRegistry registry,
            LiveUpdateMetrics liveMetrics,
            RealtimeFeedMetrics realtimeFeedMetrics,
            @ConfigProperty(name = "gtfsynq.read-buffer-size", defaultValue = "8") int readBufferSizeMb) {
        this.stateStore = stateStore;
        this.liveMetrics = liveMetrics;
        this.realtimeFeedMetrics = realtimeFeedMetrics;
        this.skippedInvalidCounter = Counter.builder("gtfs.ingest.skipped.invalid")
                .description("Feed entities skipped due to missing id or type")
                .register(registry);
        this.readBufferSizeMb = readBufferSizeMb;
    }

    private final LongHashFunction hashFunction = LongHashFunction.xx3();
    private int lastUpdateCount = 10_000;

    /// Check if the feed header has changed and update the state store if it has
    ///
    /// @param feedId  The feed ID to use for entity IDs
    /// @param feedUrl The feed URL to use for entity IDs
    /// @param buffer  The buffer containing the feed header
    ///
    /// @return true if the header has changed, false otherwise
    private boolean checkHeaderChanged(String feedId, String feedUrl, byte[] buffer) {
        var headerKey = hashFunction.hashBytes((feedId + "\0" + feedUrl).getBytes(StandardCharsets.UTF_8));
        var headerHash = hashFunction.hashBytes(buffer);

        var existingHeaderHash = stateStore.get(headerKey);

        if (headerHash == existingHeaderHash) {
            return false;
        }

        stateStore.put(headerKey, headerHash);
        return true;
    }

    /// GTFS-RT {@code FeedHeader} field numbers. The timestamp is the origin's own generation
    /// time as a POSIX epoch second; comparing it against the local clock yields the feed lag.
    private static final int HEADER_FIELD_TIMESTAMP = 3;

    /// Parses the {@code FeedHeader} protobuf and records its timestamp for the lag gauge.
    /// Feeds that omit the timestamp leave no series rather than reporting a misleading zero.
    private void recordFeedHeaderTimestamp(String feedId, byte[] headerBytes) {
        try {
            var headerCis = CodedInputStream.newInstance(headerBytes);
            while (!headerCis.isAtEnd()) {
                var tag = headerCis.readTag();
                var fieldNumber = WireFormat.getTagFieldNumber(tag);
                if (fieldNumber == HEADER_FIELD_TIMESTAMP) {
                    var epochSeconds = headerCis.readUInt64();
                    realtimeFeedMetrics.recordFeedTimestamp(feedId, epochSeconds * 1000L);
                    return;
                }
                headerCis.skipField(tag);
            }
        } catch (IOException e) {
            log.debug("Failed to parse FeedHeader timestamp for feed {}", feedId, e);
        }
    }

    /// Process a single feed entity and return a
    /// {@code BinaryFeedEntityWithMetadata} with the entity's bytes and type
    ///
    /// @param entityBytes The entity's bytes
    /// @param feedId      The feed ID to use for entity IDs
    /// @param feedTs      The feed timestamp
    ///
    /// @return A {@code BinaryFeedEntityWithMetadata} with the entity's bytes and
    /// hash, or null if unchanged or invalid (missing id/type)
    ///
    /// @throws IOException If an error occurs while reading the entity
    private BinaryFeedEntityWithMetadata processFeedEntity(byte[] entityBytes, String feedId, Instant feedTs)
            throws IOException {
        var entityCis = CodedInputStream.newInstance(entityBytes);
        var scanResult = GtfsScanner.scanEntity(entityCis);

        // Raw means everything read off the stream, before the invalid check and the dedup
        // store; entities skipped as invalid are metered by gtfs.ingest.skipped.invalid.
        if (scanResult.isTripUpdate()) {
            recordStreamStage(feedId, scanResult, Stage.RAW);
        }

        // Skip entities with missing id/type
        if (scanResult.id() == null || scanResult.type() == -1) {
            skippedInvalidCounter.increment();
            log.debug("Skipping entity with missing id/type for feed {}", feedId);
            return null;
        }

        var entityId = feedId + ":" + scanResult.id();

        var hashedId = hashFunction.hashBytes(entityId.getBytes(StandardCharsets.UTF_8));
        var hashedBytes = hashFunction.hashBytes(entityBytes);

        var existingHash = stateStore.get(hashedId);

        if (existingHash != OffHeapLongTable.EMPTY_VALUE && hashedBytes == existingHash) {
            return null;
        }

        stateStore.put(hashedId, hashedBytes);

        if (scanResult.isTripUpdate()) {
            recordStreamStage(feedId, scanResult, Stage.AFTER_STREAM);
        }

        return new BinaryFeedEntityWithMetadata(entityBytes, scanResult.type(), feedTs.getEpochSecond());
    }

    /// Records a trip update and the stop time updates it carries at one stream stage.
    private void recordStreamStage(String feedId, GtfsScanner.ScanResult scanResult, Stage stage) {
        liveMetrics.record(feedId, Kind.TRIP_UPDATE, stage, 1);
        liveMetrics.record(feedId, Kind.STOP_TIME_UPDATE, stage, scanResult.stopTimeUpdateCount());
    }

    /// Parse a native GTFS feed from an input stream
    ///
    /// @param feedId  The feed ID to use for entity IDs
    /// @param feedUrl The feed URL to use for entity IDs
    /// @param is      The input stream to read from
    /// @return A list of parsed entities
    ///
    /// @throws IOException If an error occurs while reading the stream
    public List<BinaryFeedEntityWithMetadata> parseNative(String feedId, String feedUrl, InputStream is)
            throws IOException {
        var bufferSize = readBufferSizeMb * 1024 * 1024;
        var cis = CodedInputStream.newInstance(new BufferedInputStream(is, bufferSize));

        var changedEntities = new ArrayList<BinaryFeedEntityWithMetadata>(lastUpdateCount);

        var numEntities = 0;
        var numChanged = 0;

        var currentTs = Instant.now().truncatedTo(ChronoUnit.SECONDS);

        while (!cis.isAtEnd()) {
            var tag = cis.readTag();
            var fieldNumber = WireFormat.getTagFieldNumber(tag);

            if (fieldNumber == 0) {
                break;
            } else if (fieldNumber == 1) {
                var headerBytes = cis.readByteArray();

                recordFeedHeaderTimestamp(feedId, headerBytes);

                if (!checkHeaderChanged(feedId, feedUrl, headerBytes)) {
                    log.info("Header hash match for feed {}[{}]", feedId, feedUrl);

                    return changedEntities;
                }
            } else if (fieldNumber == 2) {
                var entityBytes = cis.readByteArray();
                var typedEntity = processFeedEntity(entityBytes, feedId, currentTs);
                numEntities++;

                if (typedEntity != null) {
                    changedEntities.add(typedEntity);
                    numChanged++;
                }
            }
        }

        lastUpdateCount = changedEntities.size();

        log.info(
                "Finished parsing feed {}[{}] {} changed and {} entities total",
                feedId,
                feedUrl,
                SizeFormat.formatNumber(numChanged),
                SizeFormat.formatNumber(numEntities));

        return changedEntities;
    }
}
