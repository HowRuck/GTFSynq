package org.example.gtfsynq.ingest.config;

import io.smallrye.config.ConfigMapping;
import io.smallrye.config.WithDefault;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.example.gtfsynq.ingest.config.enums.GtfsStaticFeedFile;

/// Configuration properties for GTFS ingestion.
///
/// This class defines the structure for configuring GTFS feed sources in the
/// application.
/// Configuration is typically provided via application.properties.
///
/// Example configuration:
///
/// ```
/// gtfs:
///   sources:
///     my-agency:
///       country: DE
///       static-config:
///         url: {@code https://example.com/gtfs.zip}
///       realtime-config:
///         urls:
///           - {@code https://example.com/trip-updates}
///           - {@code https://example.com/vehicle-positions}
///         auth-query-param-name: key
///         api-key: {@code ${FEED_API_KEY}}
///         poll-interval-seconds: 60
/// ```
@ConfigMapping(prefix = "gtfs")
public interface GtfsProperties {

    /// Map of feed source configurations keyed by source name/identifier. Each entry defines
    /// the static and realtime configuration for a GTFS feed.
    Map<String, FeedSource> sources();

    /// Per-feed timeout in seconds applied to each realtime feed poll. If a single feed poll
    /// does not complete within this window, its future is failed with a TimeoutException and
    /// the rest of the batch continues. Defaults to 25 seconds.
    @WithDefault("25")
    int feedTimeoutSeconds();

    /// Timeout in seconds applied to the ingestion of a single static feed, covering download,
    /// storage and event publication. Static archives are much larger than realtime payloads
    /// and are transferred to object storage, so this window is generous by default. Defaults
    /// to 600 seconds.
    @WithDefault("600")
    int staticFeedTimeoutSeconds();

    /// Feed source configuration for a GTFS feed. Contains separate configurations for static
    /// data and realtime updates.
    interface FeedSource {

        /// Country the feed is from, as an ISO 3166-1 alpha-2 code (e.g. `DE`, `NO`, `FI`). For
        /// feeds spanning several countries (Eurostar, FlixBus) this is the operator's home
        /// country. Required; validated at startup.
        Optional<String> country();

        /// Configuration for static GTFS feed data (routes, stops, schedules, etc.).
        StaticConfig staticConfig();

        /// Configuration for realtime GTFS feed data (vehicle positions, trip updates, etc.).
        RealtimeConfig realtimeConfig();
    }

    /// Static configuration for a GTFS feed source. Only ZIP format is supported.
    interface StaticConfig {

        /// URL to the GTFS static feed ZIP file. Validated when the application starts.
        ///
        /// Empty when the source has no static feed, which lets a source configure only realtime
        /// feeds. A source may likewise configure only a static feed and leave
        /// {@link RealtimeConfig#urls()} empty.
        Optional<String> url();

        /// Map of GTFS static feed files to their respective URLs. Allows specifying custom
        /// URLs for individual GTFS files.
        Map<GtfsStaticFeedFile, String> fileUrls();

        /// Custom name mappings for GTFS files. Maps custom filenames to standard GTFS file
        /// types.
        Map<String, GtfsStaticFeedFile> nameMappings();

        /// List of GTFS static feed files that are supported/expected. If not specified,
        /// defaults to the core GTFS files: AGENCY, STOPS, ROUTES, TRIPS, STOP_TIMES.
        @WithDefault("AGENCY,STOPS,ROUTES,TRIPS,STOP_TIMES")
        List<GtfsStaticFeedFile> supportedFiles();

        /// Interval in seconds between polls of this static feed. Defaults to 300 (5 minutes).
        /// Static feeds are processed sequentially, one download at a time, and a feed's next
        /// poll is due one interval after its previous poll completed.
        @WithDefault("300")
        int pollIntervalSeconds();

        /// Name of the HTTP header that carries the API key. Empty when the feed is public or
        /// uses query-parameter auth.
        Optional<String> authHeaderName();

        /// Scheme prefixing the key in the auth header, e.g. `Bearer` so the header reads
        /// `Authorization: Bearer <key>` (opentransportdata.swiss). Empty when the header
        /// carries the bare key. Only valid together with {@link #authHeaderName()}.
        Optional<String> authHeaderScheme();

        /// Name of the query parameter that carries the API key, for providers that expect the
        /// key in the URL (Trafiklab uses `key`). Empty when the feed is public or uses header
        /// auth.
        Optional<String> authQueryParamName();

        /// API key for authenticating with the feed provider. Empty when the feed is public.
        Optional<String> apiKey();

        /// The authentication material of this static feed, resolved from the parts above.
        ///
        /// @throws IllegalArgumentException when the parts are inconsistent; startup validation
        /// reports this before the first poll
        default FeedAuth feedAuth() {
            return new FeedAuth(authHeaderName(), authHeaderScheme(), authQueryParamName(), apiKey());
        }
    }

    /// Realtime configuration for a GTFS feed source. Uses a list of URLs for all realtime
    /// feeds regardless of message type.
    interface RealtimeConfig {

        /// List of URLs for GTFS-RT feeds. Can include TripUpdates, VehiclePositions, Alerts,
        /// etc. Empty when the source has no realtime feed, which lets a source configure only
        /// a static feed.
        Optional<List<String>> urls();

        /// Name of the HTTP header to use for authentication. Empty when the feed is public.
        Optional<String> authHeaderName();

        /// Scheme prefixing the key in the auth header, e.g. `Bearer` so the header reads
        /// `Authorization: Bearer <key>` (opentransportdata.swiss). Empty when the header
        /// carries the bare key. Only valid together with {@link #authHeaderName()}.
        Optional<String> authHeaderScheme();

        /// Name of the query parameter that carries the API key, for providers that expect the
        /// key in the URL (Trafiklab uses `key`). Empty when the feed is public or uses header
        /// auth.
        Optional<String> authQueryParamName();

        /// API key for authenticating with the GTFS-RT feed provider. Empty when the feed is
        /// public.
        Optional<String> apiKey();

        /// Interval in seconds between polls for realtime updates. Defaults to 30 seconds if
        /// not specified.
        @WithDefault("30")
        int pollIntervalSeconds();

        /// The authentication material of this realtime feed, resolved from the parts above.
        ///
        /// @throws IllegalArgumentException when the parts are inconsistent; startup validation
        /// reports this before the first poll
        default FeedAuth feedAuth() {
            return new FeedAuth(authHeaderName(), authHeaderScheme(), authQueryParamName(), apiKey());
        }

        /// Checks if authentication is required for this realtime feed
        ///
        /// @return true when an API key is configured
        default boolean requiresAuth() {
            return apiKey().filter(key -> !key.isBlank()).isPresent();
        }
    }
}
