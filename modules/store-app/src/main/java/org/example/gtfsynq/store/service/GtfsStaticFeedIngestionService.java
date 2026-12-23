package org.example.gtfsynq.store.service;

import io.quarkus.runtime.StartupEvent;
import jakarta.enterprise.event.Observes;
import jakarta.inject.Singleton;
import java.nio.file.Path;
import java.util.Map;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.example.gtfsynq.shared.protocol.StaticFeedIngested;
import org.example.gtfsynq.store.adapter.outbound.database.StaticIngestionRunRepository;
import org.example.gtfsynq.store.adapter.outbound.database.StaticIngestionRunRepository.Stage;
import org.example.gtfsynq.store.service.metrics.StaticIngestionMetrics;

/// Runs a GTFS static feed revision through its stages: fetch, validate, persist.
///
/// The order is the contract of this class. Validation gates persistence, so a feed only reaches
/// the database once it is known good, and the staged archive is released only after the stage that
/// needed it is done - the persistence stage reads the same bytes the validator accepted, so nothing
/// has to be fetched or re-verified between them. Rows validation tolerated and skipped travel with
/// the report's line numbers, and the persistence stage drops exactly those.
///
/// Every outcome ends in a return rather than an exception, and the caller acknowledges the event
/// either way: the stages are idempotent, so redelivery re-fetches an unchanged archive and reaches
/// the same conclusion. The database is left holding either the new revision in full or the previous
/// one, never a mixture.
///
/// Each run is also recorded in {@code static_ingestion_runs} from take-up to outcome, so the
/// console can show which feed is ingesting and at which stage; that bookkeeping is best-effort
/// and never fails the ingestion itself.
@Singleton
@Slf4j
@RequiredArgsConstructor
public class GtfsStaticFeedIngestionService {

    private final GtfsStaticFeedValidationService validationService;

    private final GtfsStaticFeedPersistenceService persistenceService;

    private final StaticIngestionMetrics metrics;

    private final StaticIngestionRunRepository runs;

    /// Marks runs a previous stop left unfinished as interrupted, so the console never shows a
    /// stale in-progress badge after a restart. The store app runs as a single instance, so no
    /// other process can own a running run at startup.
    void onStart(@Observes StartupEvent event) {
        runs.interruptOrphanedRuns();
    }

    /// Takes one ingestion event through fetch, validation and persistence.
    ///
    /// @param event ingestion event naming the archive in object storage
    public void ingest(StaticFeedIngested event) {
        var sample = metrics.start();
        var outcome = "error";
        Path archive = null;
        var run = runs.begin(event);
        try {
            metrics.recordEventMetadata(event.getSizeBytes(), event.getIngestedAtEpochSeconds());
            var validation = validationService.stage(event);
            archive = validation.archive();
            var report = validation.report();
            if (run.isPresent() && report != null) {
                runs.recordValidation(run.getAsLong(), report);
            }
            if (!validation.valid()) {
                outcome = validation.outcome().tag();
                return;
            }
            run.ifPresent(runId -> runs.advance(runId, Stage.PERSISTING));
            var persistenceOutcome =
                    persistenceService.persist(event, archive, report == null ? Map.of() : report.skippedLines());
            outcome = persistenceOutcome.tag();
            log.debug(
                    "Static feed {} ({}) validation {} and persistence {}",
                    event.getFeedId(),
                    event.getObjectKey(),
                    validation.outcome(),
                    persistenceOutcome);
        } finally {
            try {
                validationService.discard(archive);
            } finally {
                if (run.isPresent()) {
                    runs.complete(run.getAsLong(), outcome);
                }
                metrics.complete(sample, outcome);
            }
        }
    }
}
