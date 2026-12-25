package org.example.gtfsynq.api.dto;

import java.time.OffsetDateTime;
import java.util.List;

/// One row from {@code static_feeds} with the agencies that feed describes, or, when {@code kind} is
/// {@code realtime}, one row from {@code feed_poll_state}. The ingestion columns describe the
/// feed's latest run in {@code static_ingestion_runs} and are {@code null} when no run was
/// recorded; a run is in progress while {@code ingestionFinishedAt} is {@code null}. The validation
/// columns carry that run's violation and skipped-row counts and retained samples, and are
/// {@code null} (counts) or empty (samples) when the run recorded no validation.
public record StaticFeedDto(
        String feedId,
        // ISO 3166-1 alpha-2 code from the ingest app's source config, or null when the feed
        // is not registered in the feeds table.
        String country,
        String sha256,
        String bucket,
        String objectKey,
        String sourceUrl,
        String objectEtag,
        String sourceEtag,
        String sourceLastModified,
        long sizeBytes,
        OffsetDateTime ingestedAt,
        OffsetDateTime loadedAt,
        List<String> agencyNames,
        String kind,
        String pollStatus,
        OffsetDateTime lastPolledAt,
        String ingestionStage,
        OffsetDateTime ingestionStartedAt,
        OffsetDateTime ingestionFinishedAt,
        String ingestionOutcome,
        Long validationViolations,
        Long validationSkippedRows,
        Long validationWarnings,
        List<ValidationSampleDto> validationSamples) {

    /// Copies the lists so a caller cannot change the row through them.
    public StaticFeedDto {
        agencyNames = List.copyOf(agencyNames);
        validationSamples = validationSamples == null ? List.of() : List.copyOf(validationSamples);
    }
}
