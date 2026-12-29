package org.example.gtfsynq.store.adapter.outbound.database;

import jakarta.enterprise.context.ApplicationScoped;
import java.sql.SQLException;
import java.util.OptionalLong;
import javax.sql.DataSource;
import lombok.extern.slf4j.Slf4j;
import org.example.gtfsynq.shared.protocol.StaticFeedIngested;
import org.example.gtfsynq.shared.validation.StaticValidationReport;
import org.example.gtfsynq.store.adapter.outbound.clickhouse.ClickHouseBookkeepingMirror;

/// Tracks one static-feed ingestion run from the moment its event is taken up until it
/// finishes, so the console can show which feed is ingesting and at which stage.
///
/// A run starts in {@link Stage#VALIDATING}, moves to {@link Stage#PERSISTING} once the archive
/// passed validation, and is completed with the outcome tag the ingestion metrics use. A run
/// whose store app stopped mid-flight is left with {@code finished_at} NULL until the next
/// startup marks it interrupted ({@link #interruptOrphanedRuns()}).
///
/// Writes go through the dedicated small "feed-poll-state" pool: a run spans a multi-minute
/// COPY on the main pool, and the run rows must stay writable while that transaction holds its
/// connection. Tracking is best-effort - a failure to record a run is logged and otherwise
/// ignored, because the ingestion itself must not fail over its own bookkeeping.
@ApplicationScoped
@Slf4j
public class StaticIngestionRunRepository {

    /// The stages a run moves through, named as the database enum labels them.
    public enum Stage {
        VALIDATING("validating"),
        PERSISTING("persisting");

        private final String tag;

        Stage(String tag) {
            this.tag = tag;
        }

        public String tag() {
            return tag;
        }
    }

    private static final String BEGIN_SQL = """
        INSERT INTO static_ingestion_runs (feed_id, sha256, stage, started_at)
        VALUES (?, ?, CAST(? AS static_ingestion_stage), now())
        RETURNING run_id
        """;

    private static final String ADVANCE_SQL = """
        UPDATE static_ingestion_runs
        SET stage = CAST(? AS static_ingestion_stage)
        WHERE run_id = ? AND finished_at IS NULL
        """;

    private static final String COMPLETE_SQL = """
        UPDATE static_ingestion_runs
        SET outcome = ?, finished_at = now()
        WHERE run_id = ? AND finished_at IS NULL
        """;

    private static final String INTERRUPT_ORPHANED_SQL = """
        UPDATE static_ingestion_runs
        SET outcome = 'interrupted', finished_at = now()
        WHERE finished_at IS NULL
        """;

    private static final String RECORD_VALIDATION_SQL = """
        UPDATE static_ingestion_runs
        SET violations = ?, warnings = ?, skipped_rows = ?
        WHERE run_id = ?
        """;

    private static final String INSERT_SAMPLE_SQL = """
        INSERT INTO static_ingestion_violations (run_id, file, line, field, message, type, severity)
        VALUES (?, ?, ?, ?, ?, ?, CAST(? AS validation_severity))
        """;

    private final DataSource dataSource;
    private final ClickHouseBookkeepingMirror clickHouseMirror;

    /// Uses the dedicated small "feed-poll-state" pool so a long-running static-feed
    /// transaction on the main pool cannot starve the run writes.
    public StaticIngestionRunRepository(
            @io.quarkus.agroal.DataSource("feed-poll-state") DataSource dataSource,
            ClickHouseBookkeepingMirror clickHouseMirror) {
        this.dataSource = dataSource;
        this.clickHouseMirror = clickHouseMirror;
    }

    /// Records the start of a run for the event, in the {@link Stage#VALIDATING} stage.
    ///
    /// @param event ingestion event carrying the feed id and archive digest
    /// @return the new run id, or empty when the row could not be written
    public OptionalLong begin(StaticFeedIngested event) {
        try (var connection = dataSource.getConnection();
                var statement = connection.prepareStatement(BEGIN_SQL)) {
            statement.setString(1, event.getFeedId());
            statement.setString(2, event.getSha256());
            statement.setString(3, Stage.VALIDATING.tag());
            try (var keys = statement.executeQuery()) {
                if (keys.next()) {
                    var runId = keys.getLong(1);
                    // A/B test: mirror the committed run row into ClickHouse (best-effort).
                    clickHouseMirror.mirrorRun(runId);
                    return OptionalLong.of(runId);
                }
            }
        } catch (SQLException e) {
            log.warn("Could not record the start of a static ingestion run for {}", event.getFeedId(), e);
        }
        return OptionalLong.empty();
    }

    /// Moves a run to the next stage; a run that already finished is left alone.
    ///
    /// @param runId run to advance
    /// @param stage stage the run has reached
    public void advance(long runId, Stage stage) {
        try (var connection = dataSource.getConnection();
                var statement = connection.prepareStatement(ADVANCE_SQL)) {
            statement.setString(1, stage.tag());
            statement.setLong(2, runId);
            statement.executeUpdate();
            clickHouseMirror.mirrorRun(runId);
        } catch (SQLException e) {
            log.warn("Could not advance static ingestion run {} to {}", runId, stage.tag(), e);
        }
    }

    /// Completes a run with its outcome tag; a run that already finished is left alone.
    ///
    /// @param runId run to complete
    /// @param outcome outcome tag, as the ingestion metrics record it
    public void complete(long runId, String outcome) {
        try (var connection = dataSource.getConnection();
                var statement = connection.prepareStatement(COMPLETE_SQL)) {
            statement.setString(1, outcome);
            statement.setLong(2, runId);
            statement.executeUpdate();
            clickHouseMirror.mirrorRun(runId);
        } catch (SQLException e) {
            log.warn("Could not complete static ingestion run {} with outcome {}", runId, outcome, e);
        }
    }

    /// Records the validation detail of a run: the violation and skipped-row counts on the run
    /// row, and the retained samples in {@code static_ingestion_violations}, so the console can
    /// show why a run was accepted with skips or rejected. Best-effort like the other run writes:
    /// a failure is logged and otherwise ignored.
    ///
    /// @param runId run the validation belongs to
    /// @param report validation report of the staged archive
    public void recordValidation(long runId, StaticValidationReport report) {
        try (var connection = dataSource.getConnection()) {
            connection.setAutoCommit(false);
            try (var update = connection.prepareStatement(RECORD_VALIDATION_SQL)) {
                update.setLong(1, report.violations());
                update.setLong(2, report.warnings());
                update.setLong(3, report.skippedRows());
                update.setLong(4, runId);
                update.executeUpdate();
            }
            try (var insert = connection.prepareStatement(INSERT_SAMPLE_SQL)) {
                for (var file : report.files().values()) {
                    for (var sample : file.samples()) {
                        insert.setLong(1, runId);
                        insert.setString(2, sample.file());
                        insert.setLong(3, sample.line());
                        insert.setString(4, sample.field());
                        insert.setString(5, sample.message());
                        insert.setString(6, sample.type());
                        insert.setString(7, sample.severity().name());
                        insert.addBatch();
                    }
                }
                insert.executeBatch();
            }
            connection.commit();
            clickHouseMirror.mirrorRun(runId);
            clickHouseMirror.mirrorViolations(runId);
        } catch (SQLException e) {
            log.warn("Could not record the validation detail of static ingestion run {}", runId, e);
        }
    }

    /// Marks every run still in progress as interrupted. Called once at startup: the store app
    /// runs as a single instance, so a run left unfinished when it stopped can never resume,
    /// and the console would otherwise show a stale in-progress badge forever.
    public void interruptOrphanedRuns() {
        try (var connection = dataSource.getConnection()) {
            var orphaned = new java.util.ArrayList<Long>();
            try (var select = connection.prepareStatement(
                            "SELECT run_id FROM static_ingestion_runs WHERE finished_at IS NULL");
                    var rs = select.executeQuery()) {
                while (rs.next()) {
                    orphaned.add(rs.getLong(1));
                }
            }
            try (var statement = connection.prepareStatement(INTERRUPT_ORPHANED_SQL)) {
                var interrupted = statement.executeUpdate();
                if (interrupted > 0) {
                    log.info(
                            "Marked {} static ingestion run(s) left unfinished by a previous stop as interrupted",
                            interrupted);
                    // A/B test: mirror the interrupted rows into ClickHouse (best-effort).
                    orphaned.forEach(clickHouseMirror::mirrorRun);
                }
            }
        } catch (SQLException e) {
            log.warn("Could not mark orphaned static ingestion runs as interrupted", e);
        }
    }
}
