package org.example.gtfsynq.store.service;

import jakarta.inject.Inject;
import jakarta.inject.Singleton;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.DigestOutputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Map;
import lombok.extern.slf4j.Slf4j;
import org.example.gtfsynq.shared.protocol.StaticFeedIngested;
import org.example.gtfsynq.shared.util.SizeFormat;
import org.example.gtfsynq.shared.validation.GtfsStaticArchiveValidator;
import org.example.gtfsynq.shared.validation.StaticValidationReport;
import org.example.gtfsynq.store.config.S3StorageProperties;
import org.example.gtfsynq.store.config.StaticValidationProperties;
import org.example.gtfsynq.store.service.metrics.StaticValidationMetrics;
import org.example.gtfsynq.store.service.metrics.StaticValidationMetrics.Result;
import software.amazon.awssdk.core.exception.SdkException;
import software.amazon.awssdk.core.sync.ResponseTransformer;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.GetObjectRequest;

/// Stages and validates a GTFS static archive referenced by an ingestion event.
///
/// The archive never travels over Kafka, so this fetches it from object storage, verifies the
/// SHA-256 digest carried by the event, and streams it through {@link GtfsStaticArchiveValidator}.
/// Validating here, before anything is persisted, is the point: rows reach the database only once
/// they are known good, and a revision that fails validation leaves the previous one in place.
/// Row-level problems are tolerated up to {@link StaticValidationProperties#maxSkippedRows()}: those
/// rows are skipped, logged here, and dropped at load by the line numbers the report hands over, so
/// validation and persistence agree on exactly what was left out.
///
/// The archive is streamed to a temporary file while its digest is computed, so peak memory does
/// not depend on archive size. Staging and validating are one call and the staged file is handed
/// back rather than deleted here, because the stage that follows - persistence - needs the very same
/// bytes; the caller owns the file and releases it with {@link #discard}. Nothing is retained
/// between events: a redelivered event is re-fetched and re-validated, which is idempotent, if
/// wasteful, which is why this is safe to acknowledge after a failure.
@Singleton
@Slf4j
public class GtfsStaticFeedValidationService {

    private static final String DIGEST_ALGORITHM = "SHA-256";

    private static final String TEMP_FILE_PREFIX = "gtfs-static-validation-";

    private static final String TEMP_FILE_SUFFIX = ".zip";

    private final S3Client s3Client;

    private final S3StorageProperties storageProperties;

    private final StaticValidationProperties properties;

    private final StaticValidationMetrics metrics;

    private final GtfsStaticArchiveValidator validator;

    @Inject
    public GtfsStaticFeedValidationService(
            S3Client s3Client,
            S3StorageProperties storageProperties,
            StaticValidationProperties properties,
            StaticValidationMetrics metrics) {
        this.s3Client = s3Client;
        this.storageProperties = storageProperties;
        this.properties = properties;
        this.metrics = metrics;
        this.validator = new GtfsStaticArchiveValidator(properties.maxTrackedTrips(), properties.maxTrackedIds());
    }

    /// Outcome of {@link #stage}, with the staged archive when there is one.
    ///
    /// @param outcome whether the archive may be persisted
    /// @param archive staged file, {@code null} unless the archive was fetched and validated
    /// @param report per-file validation detail, {@code null} unless the archive was read
    public record Validation(Result outcome, Path archive, StaticValidationReport report) {

        /// Whether the archive behind this result may be handed on for persistence.
        public boolean valid() {
            return outcome == Result.VALID;
        }
    }

    /// A fetched archive plus the digest computed while streaming it to disk.
    private record StagedArchive(Path path, String sha256) {}

    /// Stages the archive an ingestion event points at and validates it.
    ///
    /// The caller owns the returned archive and must release it with {@link #discard}; anything
    /// but {@link Result#VALID} hands back no file, because an archive that was rejected must not
    /// reach the database.
    ///
    /// @param event ingestion event carrying the bucket, key and digest of the stored archive
    /// @return the outcome, which is the gate the persistence stage keys on
    public Validation stage(StaticFeedIngested event) {
        if (!storageProperties.enabled()) {
            log.debug("Static feed validation is disabled, skipping {}", event.getFeedId());
            metrics.recordResult(event.getFeedId(), Result.DISABLED);
            return new Validation(Result.DISABLED, null, null);
        }

        var fetchStart = System.nanoTime();
        StagedArchive staged;
        try {
            staged = fetch(event);
        } catch (SdkException | IOException e) {
            metrics.recordResult(event.getFeedId(), Result.FETCH_FAILED);
            log.error(
                    "Static feed {} ({}) could not be staged from s3://{}/{}",
                    event.getFeedId(),
                    event.getSourceUrl(),
                    event.getBucket(),
                    event.getObjectKey(),
                    e);
            return new Validation(Result.FETCH_FAILED, null, null);
        }
        metrics.recordFetch(System.nanoTime() - fetchStart);

        if (!staged.sha256().equalsIgnoreCase(event.getSha256())) {
            metrics.recordResult(event.getFeedId(), Result.CHECKSUM_MISMATCH);
            log.warn(
                    "Static feed {} ({}) does not match the digest recorded at ingestion "
                            + "(expected {}, got {}), refusing to validate",
                    event.getFeedId(),
                    event.getObjectKey(),
                    event.getSha256(),
                    staged.sha256());
            discard(staged.path());
            return new Validation(Result.CHECKSUM_MISMATCH, null, null);
        }
        return validateArchive(event, staged.path());
    }

    /// Releases a staged archive; a {@code null} path is accepted so callers need no null check.
    public void discard(Path archive) {
        if (archive == null) {
            return;
        }
        try {
            Files.deleteIfExists(archive);
        } catch (IOException e) {
            log.warn("Could not delete temporary static archive {}", archive, e);
        }
    }

    /// Streams the archive to a temporary file, the caller owning the file afterwards.
    private StagedArchive fetch(StaticFeedIngested event) throws IOException {
        var target = Files.createTempFile(TEMP_FILE_PREFIX, TEMP_FILE_SUFFIX);
        var handedOver = false;
        try {
            var digest = MessageDigest.getInstance(DIGEST_ALGORITHM);
            var request = GetObjectRequest.builder()
                    .bucket(event.getBucket())
                    .key(event.getObjectKey())
                    .build();
            try (var sink = new DigestOutputStream(Files.newOutputStream(target), digest)) {
                s3Client.getObject(request, ResponseTransformer.toOutputStream(sink));
            }
            var staged = new StagedArchive(target, HexFormat.of().formatHex(digest.digest()));
            handedOver = true;
            return staged;
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(DIGEST_ALGORITHM + " is not available", e);
        } finally {
            if (!handedOver) {
                discard(target);
            }
        }
    }

    private Validation validateArchive(StaticFeedIngested event, Path archive) {
        var start = System.nanoTime();
        StaticValidationReport report;
        try {
            report = validator.validate(archive, properties.maxSkippedRows());
        } catch (IOException e) {
            // Unreadable as a zip: a property of the feed, not a fault on our side, so this counts
            // as invalid rather than as an operational failure.
            metrics.recordResult(event.getFeedId(), Result.INVALID);
            log.error(
                    "Static feed {} ({}) could not be read as a zip archive, treating as invalid",
                    event.getFeedId(),
                    event.getObjectKey(),
                    e);
            discard(archive);
            return new Validation(Result.INVALID, null, null);
        }
        metrics.recordValidation(event.getFeedId(), System.nanoTime() - start, report);

        if (report.valid()) {
            metrics.recordResult(event.getFeedId(), Result.VALID);
            if (report.skippedRows() > 0 || report.warnings() > 0) {
                log.warn(
                        "Static feed {} ({}) accepted with {} skipped rows (limit {}), {} warnings{}",
                        event.getFeedId(),
                        event.getObjectKey(),
                        report.skippedRows(),
                        properties.maxSkippedRows(),
                        report.warnings(),
                        report.skippedRows() > 0 ? ", dropped at load" : "");
                logSamples(report);
            } else {
                log.info(
                        "Static feed {} ({}) of size {} is valid, {} rows checked",
                        event.getFeedId(),
                        event.getObjectKey(),
                        SizeFormat.humanBytes(event.getSizeBytes()),
                        report.rowsChecked());
            }
            return new Validation(Result.VALID, archive, report);
        }

        metrics.recordResult(event.getFeedId(), Result.INVALID);
        log.warn(
                "Static feed {} ({}) is invalid: {} violations, {} warnings in {} rows checked, {} rows skipped (limit"
                        + " {}){}",
                event.getFeedId(),
                event.getObjectKey(),
                report.violations(),
                report.warnings(),
                report.rowsChecked(),
                report.skippedRows(),
                properties.maxSkippedRows(),
                incompleteNote(report));
        logSamples(report);
        // An archive that failed validation must not reach the database, so the staged copy goes now.
        discard(archive);
        return new Validation(Result.INVALID, null, report);
    }

    /// Logs the retained validation samples; capped per file by the validator, so this cannot flood.
    private static void logSamples(StaticValidationReport report) {
        report.files()
                .forEach((file, outcome) -> outcome.samples()
                        .forEach(sample -> log.warn(
                                "  {}:{} [{}] {}: {}",
                                file,
                                sample.line(),
                                sample.severity(),
                                sample.type(),
                                sample.message())));
    }

    /// Names the files whose checks did not run to completion, so a green report is not over-read.
    private static String incompleteNote(StaticValidationReport report) {
        var incomplete = report.files().entrySet().stream()
                .filter(entry -> !entry.getValue().complete())
                .map(Map.Entry::getKey)
                .toList();
        return incomplete.isEmpty() ? "" : ", not fully checked: " + incomplete;
    }
}
