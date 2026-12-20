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
}
