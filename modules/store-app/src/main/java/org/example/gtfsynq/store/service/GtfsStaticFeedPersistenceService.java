package org.example.gtfsynq.store.service;

import jakarta.inject.Singleton;
import java.io.IOException;
import java.nio.file.Path;
import java.util.Map;
import java.util.Set;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.example.gtfsynq.shared.protocol.StaticFeedIngested;
import org.example.gtfsynq.shared.util.SizeFormat;
import org.example.gtfsynq.shared.validation.GtfsStaticArchiveReader;
import org.example.gtfsynq.shared.validation.GtfsStaticArchiveReader.StaticRowSink;
import org.example.gtfsynq.store.adapter.outbound.clickhouse.ClickHouseStaticMirror;
import org.example.gtfsynq.store.adapter.outbound.database.AgencyFilterSink;
import org.example.gtfsynq.store.adapter.outbound.database.StaticFeedRepository;
import org.example.gtfsynq.store.adapter.outbound.database.StaticFeedWriter;
import org.example.gtfsynq.store.adapter.outbound.database.TripUpdateRepository;
import org.example.gtfsynq.store.config.StaticPersistenceProperties;
import org.example.gtfsynq.store.service.metrics.StaticPersistenceMetrics;
import org.example.gtfsynq.store.service.metrics.StaticPersistenceMetrics.Result;

/// Writes a validated static archive into the database.
///
/// Runs only after {@link GtfsStaticFeedValidationService} accepted the archive, so the rows it
/// streams have already cleared validation: referential integrity, duplicate keys and cell formats
/// were checked against this exact archive, and the validator's row shapes are what the writer binds.
/// Rows validation tolerated and marked as skipped arrive as line numbers and are dropped here by
/// the reader, so both stages agree on exactly what was left out; the write is otherwise a straight
/// copy rather than a re-checking import.
///
/// The archive is streamed entry by entry into one transaction that replaces the feed's previous
/// revision, so neither side ever holds a whole feed in memory and the feed is either fully at the
/// new revision or fully at the old one. A redelivered event for the revision already loaded is
/// recognised by its digest, and its archive is not parsed at all.
@Singleton
@Slf4j
@RequiredArgsConstructor
public class GtfsStaticFeedPersistenceService {

    private final StaticFeedRepository repository;

    private final TripUpdateRepository tripUpdates;

    private final ClickHouseStaticMirror clickHouseStaticMirror;

    private final StaticPersistenceProperties properties;

    private final StaticPersistenceMetrics metrics;

    private final GtfsStaticArchiveReader reader = new GtfsStaticArchiveReader();

    /// Persists the revision an archive carries.
    ///
    /// @param event ingestion event the archive was staged from
    /// @param archive the validated archive, still on local disk and owned by the caller
    /// @param skippedLines rows validation marked as skipped, keyed by GTFS file name; dropped here
    /// @return the outcome; only {@link Result#LOADED} and {@link Result#UNCHANGED} leave the feed
    /// at the revision the event describes
    public Result persist(StaticFeedIngested event, Path archive, Map<String, Set<Long>> skippedLines) {
        if (!properties.enabled()) {
            log.debug("Static feed persistence is disabled, keeping the current revision of {}", event.getFeedId());
            metrics.recordResult(event.getFeedId(), Result.DISABLED);
            return Result.DISABLED;
        }

        var start = System.nanoTime();
        log.info(
                "Persisting static feed {} revision {} from {}",
                event.getFeedId(),
                event.getSha256().length() <= 12
                        ? event.getSha256()
                        : event.getSha256().substring(0, 12),
                event.getObjectKey());
        try (var writer = repository.openRevision(event)) {
            if (!writer.unchanged()) {
                reader.read(archive, properties.batchSize(), skippedLines, sinkFor(event.getFeedId(), writer));
                var skipped =
                        skippedLines.values().stream().mapToLong(Set::size).sum();
                if (skipped > 0) {
                    log.info(
                            "Static feed {}: dropped {} rows validation marked as skipped", event.getFeedId(), skipped);
                }
            }
            writer.commit();
            if (!writer.unchanged()) {
                // The feed's static schedule has just been replaced, so the derived latest-stop
                // and terminal-stop rows were validated against a revision that no longer applies.
                // Dropping them lets each live trip rebuild its marker against the new one on its
                // next update.
                var dropped = tripUpdates.deleteLatestStopsByFeed(event.getFeedId());
                log.debug("Dropped {} derived latest-stop rows for {}", dropped, event.getFeedId());
                var droppedTerminals = tripUpdates.deleteTerminalStopsByFeed(event.getFeedId());
                log.debug("Dropped {} derived terminal-stop rows for {}", droppedTerminals, event.getFeedId());
                // A/B test: mirror the new revision into ClickHouse (async, best-effort).
                clickHouseStaticMirror.mirrorFeedAsync(event.getFeedId());
            }
            var result = writer.unchanged() ? Result.UNCHANGED : Result.LOADED;
            metrics.recordResult(event.getFeedId(), result);
            metrics.recordRows(event.getFeedId(), writer.rows(), writer.rowsByTable());
            if (log.isDebugEnabled() && !writer.unchanged()) {
                log.debug("Static feed {} wrote {} rows: {}", event.getFeedId(), writer.rows(), writer.rowsByTable());
            }
            logRevision(event, writer);
            return result;
        } catch (IOException | RuntimeException e) {
            // The writer rolls back on close, so the feed stays at its previous revision. The event
            // is acknowledged anyway: a database fault is not fixed by re-fetching the archive.
            metrics.recordResult(event.getFeedId(), Result.FAILED);
            log.error(
                    "Static feed {} ({}) could not be persisted, keeping the previous revision",
                    event.getFeedId(),
                    event.getObjectKey(),
                    e);
            return Result.FAILED;
        } finally {
            metrics.recordLoad(System.nanoTime() - start);
        }
    }

    /// The sink the archive rows are streamed into: the writer itself, or an agency-filtering
    /// decorator when the feed has an allowlist configured. The filter follows the reference
    /// chain (agency → routes → trips → stop times → services), so what reaches the database
    /// stays referentially complete; validation still reads the whole archive either way.
    private StaticRowSink sinkFor(String feedId, StaticRowSink writer) {
        var allowlist = properties.agencyAllowlist().get(feedId);
        if (allowlist == null || allowlist.isEmpty()) {
            return writer;
        }
        log.info("Static feed {}: loading only the allowlisted agencies {}", feedId, allowlist);
        return new AgencyFilterSink(writer, Set.copyOf(allowlist));
    }

    private void logRevision(StaticFeedIngested event, StaticFeedWriter writer) {
        if (writer.unchanged()) {
            log.info(
                    "Static feed {} ({}) is already the loaded revision, nothing rewritten",
                    event.getFeedId(),
                    event.getSha256());
            return;
        }
        log.info(
                "Static feed {} ({}) of size {} replaced its revision with {} rows across {} files",
                event.getFeedId(),
                event.getSha256(),
                SizeFormat.humanBytes(event.getSizeBytes()),
                SizeFormat.formatNumber(writer.rows()),
                writer.rowsByTable().size());
    }
}
