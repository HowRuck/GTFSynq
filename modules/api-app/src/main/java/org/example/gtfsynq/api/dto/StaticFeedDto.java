package org.example.gtfsynq.api.dto;

import java.time.OffsetDateTime;
import java.util.List;

/// One row from {@code static_feeds} with the agencies that feed describes, or, when {@code kind} is
/// {@code realtime}, one row from {@code feed_poll_state}. The ingestion columns describe the
/// feed's latest run in {@code static_ingestion_runs} and are {@code null} when no run was
/// recorded; a run is in progress while {@code ingestionFinishedAt} is {@code null}.
public record StaticFeedDto(
        String feedId,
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
        String ingestionOutcome) {

    /// Copies the agency names so a caller cannot change the row through its list.
    public StaticFeedDto {
        agencyNames = List.copyOf(agencyNames);
    }
}
