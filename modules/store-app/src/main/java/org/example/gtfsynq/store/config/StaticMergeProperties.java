package org.example.gtfsynq.store.config;

import io.smallrye.config.ConfigMapping;
import io.smallrye.config.WithDefault;
import io.smallrye.config.WithName;
import java.time.Duration;
import java.util.List;

/// Settings for the cross-feed stop merge.
///
/// Declared per app rather than shared for the same reason as {@link StaticPersistenceProperties}:
/// a {@code @ConfigMapping} in a library module is not part of the application's CDI index.
///
/// ```
/// gtfsynq.static.merge.enabled={@code true}
/// gtfsynq.static.merge.interval=5m
/// ```
@ConfigMapping(prefix = "gtfsynq.static.merge")
public interface StaticMergeProperties {

    /// Master switch for the merge job; when false, no scheduled run recomputes the merge tables.
    @WithDefault("true")
    boolean enabled();

    /// How often the job checks whether any feed's revision changed since the last merge.
    @WithDefault("5m")
    Duration interval();

    /// Maximum distance between two stops of different feeds for them to be match candidates,
    /// in meters.
    @WithName("radius-meters")
    @WithDefault("100")
    double radiusMeters();

    /// Minimum pg_trgm similarity between the normalized stop names of a candidate pair.
    @WithName("name-threshold")
    @WithDefault("0.6")
    double nameThreshold();

    /// location_type values that take part in matching; a blank location_type always counts as
    /// a stop.
    @WithName("location-types")
    @WithDefault("0")
    List<Integer> locationTypes();
}
