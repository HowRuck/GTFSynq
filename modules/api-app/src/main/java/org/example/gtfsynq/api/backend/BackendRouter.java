package org.example.gtfsynq.api.backend;

import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.context.ContextNotActiveException;
import jakarta.inject.Inject;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Function;
import org.eclipse.microprofile.config.inject.ConfigProperty;
import org.example.gtfsynq.api.dto.OverviewDto;
import org.example.gtfsynq.api.dto.PageResponse;
import org.example.gtfsynq.api.dto.RouteDto;
import org.example.gtfsynq.api.dto.StaticFeedDto;
import org.example.gtfsynq.api.dto.StationBoardEntryDto;
import org.example.gtfsynq.api.dto.StopClusterDto;
import org.example.gtfsynq.api.dto.StopDto;
import org.example.gtfsynq.api.dto.StopTimeUpdateDto;
import org.example.gtfsynq.api.dto.TripDto;
import org.example.gtfsynq.api.dto.TripMarkerDto;
import org.example.gtfsynq.api.dto.TripUpdateDto;
import org.example.gtfsynq.api.observability.ShadowReadMetrics;
import org.example.gtfsynq.api.repository.ClickHouseQueryRepository;
import org.example.gtfsynq.api.repository.GtfsQueryRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/// Routes every query to the backend of the current request, and - when shadow reads are
/// enabled - also executes it on the other backend for the A/B comparison
/// (docs/clickhouse-evaluation.md).
///
/// Entry points depend on this class instead of a concrete repository, so the console can
/// switch backends per request. The selected backend answers synchronously and its result is
/// returned; the other backend runs on a virtual thread afterwards, so the shadow query never
/// delays the response, and its duration, failures and result mismatches are recorded in
/// {@link ShadowReadMetrics}. Both backends therefore see the identical request load, which is
/// what makes the comparison fair.
///
/// Callers without a request context - the scheduled marker refresh - get the configured
/// default backend and no shadow (the marker snapshot already refreshes every backend on its
/// timer).
@ApplicationScoped
public class BackendRouter implements QueryBackend {

    private static final Logger log = LoggerFactory.getLogger(BackendRouter.class);

    private final GtfsQueryRepository postgres;
    private final ClickHouseQueryRepository clickHouse;
    private final BackendContext context;
    private final Backend defaultBackend;
    private final ShadowReadMetrics shadowMetrics;
    private final boolean shadowReads;
    private final boolean shadowCompareResults;

    @Inject
    public BackendRouter(
            GtfsQueryRepository postgres,
            ClickHouseQueryRepository clickHouse,
            BackendContext context,
            ShadowReadMetrics shadowMetrics,
            @ConfigProperty(name = "gtfsynq.api.backend", defaultValue = "postgres") String defaultBackend,
            @ConfigProperty(name = "gtfsynq.api.shadow-reads", defaultValue = "false") boolean shadowReads,
            @ConfigProperty(name = "gtfsynq.api.shadow-compare-results", defaultValue = "true")
                    boolean shadowCompareResults) {
        this.postgres = postgres;
        this.clickHouse = clickHouse;
        this.context = context;
        this.shadowMetrics = shadowMetrics;
        this.defaultBackend = Backend.parse(defaultBackend, Backend.POSTGRES);
        this.shadowReads = shadowReads;
        this.shadowCompareResults = shadowCompareResults;
    }

    /// The backend of the current request, or the configured default when no request context is
    /// active (scheduled jobs, startup warm-up).
    public Backend currentBackend() {
        try {
            return context.get();
        } catch (ContextNotActiveException e) {
            return defaultBackend;
        }
    }

    /// The backend implementation for an explicit backend, for callers without a request
    /// context that still need a specific one (the marker snapshot's per-backend refresh, the
    /// shadow read).
    public QueryBackend backendFor(Backend backend) {
        return backend == Backend.CLICKHOUSE ? clickHouse : postgres;
    }

    /// Runs the query on the selected backend and returns its result; with shadow reads enabled,
    /// also runs it on the other backend on a virtual thread and tracks the outcome.
    private <T> T route(String method, Function<QueryBackend, T> query) {
        var primary = currentBackend();
        var result = query.apply(backendFor(primary));
        if (shadowReads) {
            var shadow = primary == Backend.POSTGRES ? Backend.CLICKHOUSE : Backend.POSTGRES;
            Thread.ofVirtual().name("shadow-" + method).start(() -> runShadow(method, shadow, query, result));
        }
        return result;
    }

    private <T> void runShadow(String method, Backend shadow, Function<QueryBackend, T> query, T primaryResult) {
        var start = System.nanoTime();
        try {
            var shadowResult = query.apply(backendFor(shadow));
            shadowMetrics.recordDuration(shadow, method, System.nanoTime() - start, "success");
            if (shadowCompareResults && !Objects.equals(primaryResult, shadowResult)) {
                shadowMetrics.recordMismatch(method);
                log.debug(
                        "Shadow mismatch on {} ({}): primary={} shadow={}",
                        method,
                        shadow,
                        primaryResult,
                        shadowResult);
            }
        } catch (RuntimeException e) {
            shadowMetrics.recordDuration(shadow, method, System.nanoTime() - start, "error");
            shadowMetrics.recordError(shadow, method);
            log.debug("Shadow query failed on {} ({})", method, shadow, e);
        }
    }

    @Override
    public OverviewDto overview() {
        return route("overview", QueryBackend::overview);
    }

    @Override
    public List<String> feedIds() {
        return route("feedIds", QueryBackend::feedIds);
    }

    @Override
    public PageResponse<StaticFeedDto> staticFeeds(int page, int size) {
        return route("staticFeeds", backend -> backend.staticFeeds(page, size));
    }

    @Override
    public PageResponse<StaticFeedDto> staticFeeds(
            int page,
            int size,
            boolean includeRealtime,
            String feedId,
            String search,
            String kind,
            String sort,
            String direction) {
        return route(
                "staticFeeds",
                backend -> backend.staticFeeds(page, size, includeRealtime, feedId, search, kind, sort, direction));
    }

    @Override
    public List<String> agencyNames(String feedId) {
        return route("agencyNames", backend -> backend.agencyNames(feedId));
    }

    @Override
    public PageResponse<RouteDto> routes(
            String feedId, String search, Integer routeType, int page, int size, String sort, String direction) {
        return route("routes", backend -> backend.routes(feedId, search, routeType, page, size, sort, direction));
    }

    @Override
    public PageResponse<StopDto> stops(
            String feedId, String search, Integer locationType, int page, int size, String sort, String direction) {
        return route("stops", backend -> backend.stops(feedId, search, locationType, page, size, sort, direction));
    }

    @Override
    public PageResponse<StopClusterDto> stopClusters(
            String feedId,
            String search,
            Integer minMemberCount,
            Integer maxMemberCount,
            Integer minFeedCount,
            boolean stationLevel,
            int page,
            int size,
            String sort,
            String direction) {
        return route(
                "stopClusters",
                backend -> backend.stopClusters(
                        feedId,
                        search,
                        minMemberCount,
                        maxMemberCount,
                        minFeedCount,
                        stationLevel,
                        page,
                        size,
                        sort,
                        direction));
    }

    @Override
    public PageResponse<TripDto> trips(
            String feedId, String search, Integer directionId, int page, int size, String sort, String direction) {
        return route("trips", backend -> backend.trips(feedId, search, directionId, page, size, sort, direction));
    }

    @Override
    public PageResponse<TripUpdateDto> liveTripUpdates(
            String feedId,
            String search,
            String agency,
            String route,
            Integer routeType,
            int page,
            int size,
            String sort,
            String direction,
            boolean includeTotal) {
        return route(
                "liveTripUpdates",
                backend -> backend.liveTripUpdates(
                        feedId, search, agency, route, routeType, page, size, sort, direction, includeTotal));
    }

    @Override
    public Optional<TripUpdateDto> liveTripUpdate(long tripUpdateId) {
        return route("liveTripUpdate", backend -> backend.liveTripUpdate(tripUpdateId));
    }

    @Override
    public List<TripMarkerDto> liveTripMarkers() {
        return route("liveTripMarkers", QueryBackend::liveTripMarkers);
    }

    @Override
    public List<StopTimeUpdateDto> liveStopTimeUpdates(long tripUpdateId) {
        return route("liveStopTimeUpdates", backend -> backend.liveStopTimeUpdates(tripUpdateId));
    }

    @Override
    public List<StationBoardEntryDto> stationBoard(
            String stopUid, String direction, Instant from, Instant to, int limit) {
        return route("stationBoard", backend -> backend.stationBoard(stopUid, direction, from, to, limit));
    }
}
