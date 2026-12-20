package org.example.gtfsynq.store.config;

import io.smallrye.config.ConfigMapping;
import io.smallrye.config.WithDefault;
import io.smallrye.config.WithName;
import java.util.List;
import java.util.Map;

/// Settings for writing validated static archives into the database.
///
/// Declared per app rather than shared for the same reason as {@link S3StorageProperties}: a
/// {@code @ConfigMapping} in a library module is not part of the application's CDI index.
///
/// ```
/// gtfsynq.static.persistence.enabled={@code true}
/// gtfsynq.static.persistence.batch-size=5000
/// ```
@ConfigMapping(prefix = "gtfsynq.static.persistence")
public interface StaticPersistenceProperties {

    /// Master switch for the persistence stage; when false, a validated archive is validated and
    /// dropped, leaving whatever revision is in the database untouched.
    @WithDefault("true")
    boolean enabled();

    /// Rows handed from the archive reader to the database writer per batch.
    ///
    /// Bigger batches mean fewer round trips and fewer statements, at the cost of holding the
    /// batch in memory; 5000 keeps a multi-million row {@code stop_times.txt} flat in memory while
    /// still amortising the round trip over many rows.
    @WithName("batch-size")
    @WithDefault("5000")
    int batchSize();

    /// Agency allowlist per feed id, keyed by the feed's {@code feed_id}. When a feed has an
    /// entry, only rows of the listed agencies are loaded — their routes, trips, stop times
    /// and calendar services follow the reference chain, and stops load in full (they are read
    /// before stop_times, so usage-filtering them would need a second pass). Feeds without an
    /// entry load completely; an empty map disables filtering everywhere.
    ///
    /// Values must match the archive's {@code agency.txt} {@code agency_id} cells exactly.
    /// Validation still reads the whole archive — the filter only reduces what is written.
    ///
    /// Changing the list does not reload an already loaded revision: the archive digest is
    /// unchanged, so the newly allowed agencies load with the next upstream revision. To force
    /// an immediate reload, clear the feed's {@code static_feeds.sha256}.
    Map<String, List<String>> agencyAllowlist();
}
