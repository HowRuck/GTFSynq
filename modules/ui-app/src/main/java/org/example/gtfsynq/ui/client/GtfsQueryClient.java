package org.example.gtfsynq.ui.client;

import com.vaadin.flow.server.VaadinSession;
import com.vaadin.quarkus.annotation.VaadinServiceEnabled;
import io.grpc.StatusRuntimeException;
import io.quarkus.grpc.GrpcClient;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.function.Supplier;
import org.eclipse.microprofile.config.inject.ConfigProperty;
import org.example.gtfsynq.shared.protocol.query.AgencyNamesRequest;
import org.example.gtfsynq.shared.protocol.query.FeedIdsRequest;
import org.example.gtfsynq.shared.protocol.query.GtfsQueryServiceGrpc;
import org.example.gtfsynq.shared.protocol.query.OverviewRequest;
import org.example.gtfsynq.shared.protocol.query.PageInfo;
import org.example.gtfsynq.shared.protocol.query.Route;
import org.example.gtfsynq.shared.protocol.query.RoutesRequest;
import org.example.gtfsynq.shared.protocol.query.StaticFeed;
import org.example.gtfsynq.shared.protocol.query.StaticFeedsRequest;
import org.example.gtfsynq.shared.protocol.query.StationBoardRequest;
import org.example.gtfsynq.shared.protocol.query.Stop;
import org.example.gtfsynq.shared.protocol.query.StopCluster;
import org.example.gtfsynq.shared.protocol.query.StopClustersRequest;
import org.example.gtfsynq.shared.protocol.query.StopTimeUpdatesRequest;
import org.example.gtfsynq.shared.protocol.query.StopsRequest;
import org.example.gtfsynq.shared.protocol.query.Trip;
import org.example.gtfsynq.shared.protocol.query.TripMarkersRequest;
import org.example.gtfsynq.shared.protocol.query.TripUpdateRequest;
import org.example.gtfsynq.shared.protocol.query.TripUpdatesRequest;
import org.example.gtfsynq.shared.protocol.query.TripsRequest;
import org.example.gtfsynq.ui.data.BoardDirection;
import org.example.gtfsynq.ui.data.DataAccessException;
import org.example.gtfsynq.ui.data.LiveTripSource;
import org.example.gtfsynq.ui.data.MarkerSnapshot;
import org.example.gtfsynq.ui.data.MarkerSource;
import org.example.gtfsynq.ui.data.OverviewSnapshot;
import org.example.gtfsynq.ui.data.PageQuery;
import org.example.gtfsynq.ui.data.PagedResult;
import org.example.gtfsynq.ui.data.StationBoardRow;
import org.example.gtfsynq.ui.data.StationBoardSource;
import org.example.gtfsynq.ui.data.StopRow;
import org.example.gtfsynq.ui.data.TripRow;
import org.example.gtfsynq.ui.i18n.UiI18nProvider;
import org.jspecify.annotations.Nullable;

/// The console's only data source.
///
/// Queries are unary gRPC requests to {@code api-app}; the blocking stub is used because Vaadin
/// views need the data before rendering and Quarkus runs the servlet request on a worker thread.
/// The feed id list is the one cached query: every view asks for it on construction, and it
/// changes only when feeds are added or removed. The marker snapshot is also watched as one
/// application-wide server stream, so live views can push refreshed markers to their sessions
/// instead of polling.
@ApplicationScoped
@SuppressWarnings("NotNullFieldNotInitialized")
public class GtfsQueryClient implements LiveTripSource, MarkerSource, StationBoardSource {

    private static final long DEADLINE_SECONDS = 15;

    /// Deadline for the marker query. It is the heaviest call - every positioned trip in one
    /// unpaged reply - so it gets a shorter budget than the paged queries: abandoning it and
    /// retrying on the next poll is better than leaving the map waiting. The statement timeout on
    /// the API side is 15 s, so this deadline fires first and the view still gets an answer.
    @ConfigProperty(name = "gtfsynq.ui.map.deadline-seconds", defaultValue = "10")
    long markerDeadlineSeconds = 10;

    @Inject
    @GrpcClient("gtfs-api")
    GtfsQueryServiceGrpc.GtfsQueryServiceBlockingStub stub;

    @Inject
    @VaadinServiceEnabled
    UiI18nProvider i18n;

    /// Owns the application-wide marker stream and its watcher fan-out.
    @Inject
    MarkerStream markerStream;

    /// The feed id list behind {@link #feedIds()}, cached so a navigation does not re-query it.
    private final FeedIdsCache feedIdsCache = new FeedIdsCache(() ->
            call(() -> stub().listFeedIds(FeedIdsRequest.getDefaultInstance()).getFeedIdsList()));

    /// Subscribes to refreshed marker snapshots, starting with the latest one when available.
    ///
    /// Delegates to {@link MarkerStream}, which owns the stream lifecycle and cached snapshot. The
    /// listener runs on the marker-stream thread (or synchronously on subscribe for the cached first
    /// snapshot), so it must hand component work to {@code UI.access()}.
    ///
    /// @param listener receives each snapshot
    /// @return a handle that removes the listener when closed
    public AutoCloseable watchTripMarkers(Consumer<MarkerSnapshot> listener) {
        return markerStream.watch(listener);
    }

    /// The landing page's counts, health buckets and freshness, as the console's own snapshot. The
    /// reply is read here so no view or card has to know the protocol message.
    public OverviewSnapshot overview() {
        return OverviewSnapshots.of(
                call(() -> stub().getOverview(OverviewRequest.getDefaultInstance())), Instant.now());
    }

    /// The feed ids the feed selector offers, served from a short-lived cache: every table view
    /// asks for them when it is built, and the list changes only when feeds are added or removed.
    public List<String> feedIds() {
        return feedIdsCache.get();
    }

    /// Agency names, optionally limited to one feed.
    public List<String> agencyNames(@Nullable String feedId) {
        var request = AgencyNamesRequest.newBuilder();
        if (feedId != null && !feedId.isBlank()) {
            request.setFeedId(feedId);
        }
        return call(() -> stub().listAgencyNames(request.build()).getAgencyNamesList());
    }

    public PagedResult<StaticFeed> staticFeeds(int page, int size) {
        return staticFeeds(page, size, false);
    }

    public PagedResult<StaticFeed> staticFeeds(int page, int size, boolean includeRealtime) {
        return staticFeeds(page, size, includeRealtime, null, null, null, null, "asc");
    }

    public PagedResult<StaticFeed> staticFeeds(
            int page,
            int size,
            boolean includeRealtime,
            @Nullable String feedId,
            @Nullable String search,
            @Nullable String kind,
            @Nullable String sort,
            @Nullable String direction) {
        var request = StaticFeedsRequest.newBuilder()
                .setPage(page)
                .setSize(size)
                .setIncludeRealtime(includeRealtime)
                .setSort(sort == null ? "" : sort)
                .setDirection(direction == null ? "asc" : direction);
        if (feedId != null) {
            request.setFeedId(feedId);
        }
        if (search != null && !search.isBlank()) {
            request.setSearch(search);
        }
        if (kind != null) {
            request.setKind(kind);
        }
        return call(() -> {
            var reply = stub().listStaticFeeds(request.build());
            return page(reply.getItemsList(), reply.getPage());
        });
    }

    public PagedResult<Route> routes(PageQuery query) {
        var request = RoutesRequest.newBuilder()
                .setSearch(query.search())
                .setPage(query.page())
                .setSize(query.size())
                .setSort(query.sort())
                .setDirection(query.direction());
        if (query.feedId() != null) {
            request.setFeedId(query.feedId());
        }
        if (query.routeType() != null) {
            request.setRouteType(query.routeType());
        }
        return call(() -> {
            var reply = stub().listRoutes(request.build());
            return page(reply.getItemsList(), reply.getPage());
        });
    }

    public PagedResult<Stop> stops(PageQuery query) {
        var request = StopsRequest.newBuilder()
                .setSearch(query.search())
                .setPage(query.page())
                .setSize(query.size())
                .setSort(query.sort())
                .setDirection(query.direction());
        if (query.feedId() != null) {
            request.setFeedId(query.feedId());
        }
        if (query.locationType() != null) {
            request.setLocationType(query.locationType());
        }
        return call(() -> {
            var reply = stub().listStops(request.build());
            return page(reply.getItemsList(), reply.getPage());
        });
    }

    public PagedResult<StopCluster> stopClusters(PageQuery query) {
        return stopClusters(query, false);
    }

    /// The cluster list at station level: each cluster folded into its parent station's cluster,
    /// so a picker lists one entry per station instead of one per platform.
    public PagedResult<StopCluster> stationClusters(PageQuery query) {
        return stopClusters(query, true);
    }

    private PagedResult<StopCluster> stopClusters(PageQuery query, boolean stationLevel) {
        var request = StopClustersRequest.newBuilder()
                .setSearch(query.search())
                .setPage(query.page())
                .setSize(query.size())
                .setSort(query.sort())
                .setDirection(query.direction())
                .setStationLevel(stationLevel);
        if (query.feedId() != null) {
            request.setFeedId(query.feedId());
        }
        var clusterSize = query.clusterSize();
        if (clusterSize != null) {
            if (clusterSize.minMemberCount() != null) {
                request.setMinMemberCount(clusterSize.minMemberCount());
            }
            if (clusterSize.maxMemberCount() != null) {
                request.setMaxMemberCount(clusterSize.maxMemberCount());
            }
            if (clusterSize.minFeedCount() != null) {
                request.setMinFeedCount(clusterSize.minFeedCount());
            }
        }
        return call(() -> {
            var reply = stub().listStopClusters(request.build());
            return page(reply.getItemsList(), reply.getPage());
        });
    }

    /// The board of one merged stop cluster over {@code [from, to)}: live predictions with the
    /// static schedule filling the gaps of trips that are live.
    @Override
    public List<StationBoardRow> stationBoard(
            String stopUid, BoardDirection direction, Instant from, Instant to, int limit) {
        var request = StationBoardRequest.newBuilder()
                .setStopUid(stopUid)
                .setDirection(direction.name())
                .setFrom(timestamp(from))
                .setTo(timestamp(to))
                .setLimit(limit)
                .build();
        return call(() -> StationBoardRows.of(stub().getStationBoard(request).getItemsList()));
    }

    private static com.google.protobuf.Timestamp timestamp(Instant value) {
        return com.google.protobuf.Timestamp.newBuilder()
                .setSeconds(value.getEpochSecond())
                .setNanos(value.getNano())
                .build();
    }

    public PagedResult<Trip> trips(PageQuery query) {
        var request = TripsRequest.newBuilder()
                .setSearch(query.search())
                .setPage(query.page())
                .setSize(query.size())
                .setSort(query.sort())
                .setDirection(query.direction());
        if (query.feedId() != null) {
            request.setFeedId(query.feedId());
        }
        if (query.directionId() != null) {
            request.setDirectionId(query.directionId());
        }
        return call(() -> {
            var reply = stub().listTrips(request.build());
            return page(reply.getItemsList(), reply.getPage());
        });
    }

    /// One page of live trips.
    ///
    /// {@code count=false} skips the exact total, which is the expensive half of a filtered page
    /// on a table holding millions of live trips. The grid asks for a page this way and reads the
    /// total from a separate one-row request, so a filter change costs one count, not one per page
    /// query.
    @Override
    public PagedResult<TripRow> tripUpdates(PageQuery query, boolean count) {
        var request = TripUpdatesRequest.newBuilder()
                .setSearch(query.search())
                .setPage(query.page())
                .setSize(query.size())
                .setSort(query.sort())
                .setDirection(query.direction())
                .setCount(count);
        if (query.feedId() != null) {
            request.setFeedId(query.feedId());
        }
        if (query.agency() != null) {
            request.setAgency(query.agency());
        }
        if (query.route() != null) {
            request.setRoute(query.route());
        }
        if (query.routeType() != null) {
            request.setRouteType(query.routeType());
        }
        return call(() -> {
            var reply = stub().listTripUpdates(request.build());
            return page(reply.getItemsList().stream().map(TripRows::of).toList(), reply.getPage());
        });
    }

    /// One live trip by id, for opening the detail pane from a map marker.
    @Override
    public TripRow tripRow(long tripUpdateId) {
        return TripRows.of(call(() -> stub().getTripUpdate(TripUpdateRequest.newBuilder()
                .setTripUpdateId(tripUpdateId)
                .build())));
    }

    /// Every live trip that has a position, for the map; unpaged on purpose. The snapshot also says when
    /// the API computed it, so the view can tell how old the cached markers are.
    @Override
    public MarkerSnapshot tripMarkers() {
        return call(
                () -> MarkerSnapshots.of(
                        stub(markerDeadlineSeconds).listTripMarkers(TripMarkersRequest.getDefaultInstance()),
                        Instant.now()),
                markerDeadlineSeconds);
    }

    /// The deadline the map's marker query runs under, so the view can bound its loading state.
    @Override
    public long markerDeadlineSeconds() {
        return markerDeadlineSeconds;
    }

    /// Stops of one live trip: static schedule merged with the live stop time updates.
    public List<StopRow> stopTimeUpdates(long tripUpdateId) {
        var request = StopTimeUpdatesRequest.newBuilder()
                .setTripUpdateId(tripUpdateId)
                .build();
        return call(() -> stub().listStopTimeUpdates(request).getItemsList().stream()
                .map(StopRows::of)
                .toList());
    }

    private GtfsQueryServiceGrpc.GtfsQueryServiceBlockingStub stub() {
        return stub(DEADLINE_SECONDS);
    }

    private GtfsQueryServiceGrpc.GtfsQueryServiceBlockingStub stub(long deadlineSeconds) {
        return stub.withDeadlineAfter(deadlineSeconds, TimeUnit.SECONDS);
    }

    private static <T> PagedResult<T> page(List<T> items, PageInfo info) {
        return new PagedResult<>(items, info.getTotal());
    }

    private <T> T call(Supplier<T> action) {
        return call(action, DEADLINE_SECONDS);
    }

    private <T> T call(Supplier<T> action, long deadlineSeconds) {
        try {
            return action.get();
        } catch (StatusRuntimeException e) {
            throw new DataAccessException(friendlyMessage(e, deadlineSeconds), e);
        }
    }

    private String friendlyMessage(StatusRuntimeException e, long deadlineSeconds) {
        return switch (e.getStatus().getCode()) {
            case UNAVAILABLE -> translate("error.api.unavailable");
            case DEADLINE_EXCEEDED -> translate("error.api.deadline", deadlineSeconds);
            case INVALID_ARGUMENT, NOT_FOUND, FAILED_PRECONDITION -> description(e, translate("error.api.rejected"));
            // INTERNAL and the rest: the API puts the failure's detail in the status description,
            // so show it instead of the bare code.
            default ->
                description(e, translate("error.api.status", e.getStatus().getCode()));
        };
    }

    /// Translates a gRPC failure. Grid data providers fetch on background threads where Vaadin has
    /// no current service or session; fall back to English there instead of throwing an
    /// {@code I18NProvider} error that masks the real gRPC status.
    private String translate(String key, Object... params) {
        var session = VaadinSession.getCurrent();
        var locale = session == null ? Locale.ENGLISH : session.getLocale();
        return i18n.getTranslation(key, locale, params);
    }

    private static String description(StatusRuntimeException e, String fallback) {
        var description = e.getStatus().getDescription();
        return description == null || description.isBlank() ? fallback : description;
    }
}
