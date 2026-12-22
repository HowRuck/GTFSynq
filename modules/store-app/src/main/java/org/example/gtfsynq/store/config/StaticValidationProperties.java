package org.example.gtfsynq.store.config;

import io.smallrye.config.ConfigMapping;
import io.smallrye.config.WithDefault;
import io.smallrye.config.WithName;

/// Settings for validating staged static archives before they are persisted.
///
/// Declared per app rather than shared for the same reason as {@link S3StorageProperties}: a
/// {@code @ConfigMapping} in a library module is not part of the application's CDI index.
///
/// ```
/// gtfsynq.static.validation.max-skipped-rows={@code 100}
/// gtfsynq.static.validation.max-tracked-ids={@code 4000000}
/// gtfsynq.static.validation.max-tracked-trips={@code 1000000}
/// ```
@ConfigMapping(prefix = "gtfsynq.static.validation")
public interface StaticValidationProperties {

    /// How many bad rows an archive may carry before validation rejects it.
    ///
    /// Row-level problems — a bad cell, a dangling reference, a duplicate key — skip their row
    /// instead of rejecting the archive while the total stays within this limit; the skipped rows
    /// are dropped at load and logged, and rows referencing a skipped dimension row are skipped in
    /// turn. File-level problems (a missing file or column, an unreadable CSV) and decreasing stop
    /// sequences always reject the archive, whatever this value. Zero restores the strict
    /// all-or-nothing behavior.
    @WithName("max-skipped-rows")
    @WithDefault("100")
    int maxSkippedRows();

    /// Upper bound on distinct ids held per index (stops, routes, trips, services) during
    /// validation. Four indexes exist, each a long[] at 50% load factor: at the default of 4M
    /// entries each index caps at ~64 MiB, ~256 MiB total. When an index hits this cap, referential
    /// and duplicate checks for the affected files are reported as not fully checked rather than
    /// validated against a partial index. Lower this for deployments that only ingest small
    /// regional feeds; raise it for national-scale archives.
    @WithName("max-tracked-ids")
    @WithDefault("4000000")
    int maxTrackedIds();

    /// Upper bound on distinct trips tracked by the stop-sequence monotonicity check when
    /// stop_times.txt turns out not to be grouped by trip. Stored in a HashMap<String, Long> at
    /// roughly 100-150 bytes per entry: at the default of 1M trips this caps at ~100-150 MiB.
    /// Well-formed feeds group trips together and never escalate to per-trip tracking, so this
    /// only matters for malformed or adversarial archives. When the cap is hit, the file is
    /// reported as not fully checked.
    @WithName("max-tracked-trips")
    @WithDefault("1000000")
    int maxTrackedTrips();
}
