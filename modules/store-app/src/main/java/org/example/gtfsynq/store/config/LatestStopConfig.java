package org.example.gtfsynq.store.config;

import io.smallrye.config.ConfigMapping;
import io.smallrye.config.WithDefault;
import java.time.Duration;

/// Settings for the job that advances the materialized latest-stop cursor.
@ConfigMapping(prefix = "gtfsynq.markers")
public interface LatestStopConfig {

    /// How often the advancer scans for rows whose next stop time has passed.
    @WithDefault("10s")
    Duration advanceInterval();

    /// Maximum number of due rows rebuilt in one run.
    @WithDefault("5000")
    int advanceBatchSize();
}
