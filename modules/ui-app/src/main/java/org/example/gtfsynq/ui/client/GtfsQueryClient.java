package org.example.gtfsynq.ui.client;

import com.vaadin.flow.server.VaadinSession;
import com.vaadin.quarkus.annotation.VaadinServiceEnabled;
import io.grpc.StatusRuntimeException;
import io.quarkus.grpc.GrpcClient;
import io.quarkus.runtime.ShutdownEvent;
import io.quarkus.runtime.StartupEvent;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.event.Observes;
import jakarta.inject.Inject;
import java.time.Duration;
import java.time.Instant;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.function.Supplier;
import lombok.extern.slf4j.Slf4j;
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
import org.example.gtfsynq.shared.protocol.query.Stop;
import org.example.gtfsynq.shared.protocol.query.StopTimeUpdatesRequest;
import org.example.gtfsynq.shared.protocol.query.StopsRequest;
import org.example.gtfsynq.shared.protocol.query.Trip;
import org.example.gtfsynq.shared.protocol.query.TripMarkersReply;
import org.example.gtfsynq.shared.protocol.query.TripMarkersRequest;
import org.example.gtfsynq.shared.protocol.query.TripUpdateRequest;
import org.example.gtfsynq.shared.protocol.query.TripUpdatesRequest;
import org.example.gtfsynq.shared.protocol.query.TripsRequest;
import org.example.gtfsynq.ui.data.DataAccessException;
import org.example.gtfsynq.ui.data.LiveTripSource;
import org.example.gtfsynq.ui.data.MarkerSnapshot;
import org.example.gtfsynq.ui.data.MarkerSource;
import org.example.gtfsynq.ui.data.OverviewSnapshot;
import org.example.gtfsynq.ui.data.PageQuery;
import org.example.gtfsynq.ui.data.PagedResult;
import org.example.gtfsynq.ui.data.StopRow;
import org.example.gtfsynq.ui.data.TripRow;
import org.example.gtfsynq.ui.i18n.UiI18nProvider;
import org.jspecify.annotations.Nullable;

/// The console's only data source.
///
/// Queries are unary gRPC requests to {@code api-app}; the blocking stub is used because Vaadin
/// views need the data before rendering and Quarkus runs the servlet request on a worker thread.
/// The marker snapshot is also watched as one application-wide server stream, so live views can
/// push refreshed markers to their sessions instead of polling.
@ApplicationScoped
@Slf4j
public class GtfsQueryClient implements LiveTripSource, MarkerSource {

    private static final long DEADLINE_SECONDS = 15;

    /// Longest wait between reconnects after the marker stream drops, regardless of how many
    /// consecutive failures came before.
    private static final Duration MAX_STREAM_RETRY = Duration.ofSeconds(30);

    /// Deadline for the marker query. It is the heaviest call - every positioned trip in one
    /// unpaged reply - so it gets a shorter budget than the paged queries: abandoning it and
    /// retrying on the next poll is better than leaving the map waiting. The statement timeout on
    /// the API side is 15 s, so this deadline fires first and the view still gets an answer.
    @ConfigProperty(name = "gtfsynq.ui.map.deadline-seconds", defaultValue = "10")
    long markerDeadlineSeconds = 10;

    @Inject
    @GrpcClient("gtfs-api")
    GtfsQueryServiceGrpc.GtfsQueryServiceBlockingStub stub;

    /// How long to wait before reconnecting the marker stream after it ends or fails. The wait
    /// doubles on consecutive failures up to {@link #MAX_STREAM_RETRY}.
    @ConfigProperty(name = "gtfsynq.ui.map.stream-retry", defaultValue = "5s")
    Duration markerStreamRetry = Duration.ofSeconds(5);

    @Inject
    @VaadinServiceEnabled
    UiI18nProvider i18n;

    /// Views attached to their own UI, each receiving every refreshed marker snapshot on the
    /// marker-stream thread.
    private final CopyOnWriteArrayList<Consumer<MarkerSnapshot>> markerWatchers = new CopyOnWriteArrayList<>();

    /// The latest snapshot received on the marker stream, delivered immediately to a new watcher
    /// so an attaching view draws markers without waiting for the next refresh tick.
    private volatile @Nullable MarkerSnapshot latestMarkers;

    private @Nullable Thread markerStreamThread;

    /// Starts the single application-wide marker watch on a virtual thread, so the live views
    /// share one stream to api-app no matter how many browser sessions are open.
    void startMarkerStream(@Observes StartupEvent event) {
        markerStreamThread = Thread.ofVirtual().name("gtfs-marker-stream").start(this::watchMarkers);
    }

    void stopMarkerStream(@Observes ShutdownEvent event) {
        var thread = markerStreamThread;
        if (thread != null) {
            thread.interrupt();
        }
    }

    /// Subscribes to refreshed marker snapshots, starting with the latest one when available.
    ///
    /// Called on the UI thread by an attaching view; the listener itself runs on the marker-stream
    /// thread (or synchronously on subscribe for the cached first snapshot), so it must hand
    /// component work to {@code UI.access()}.
    ///
    /// @param listener receives each snapshot
    /// @return a handle that removes the listener when closed
    public AutoCloseable watchTripMarkers(Consumer<MarkerSnapshot> listener) {
        markerWatchers.add(listener);
        var current = latestMarkers;
        if (current != null && !deliver(listener, current)) {
            markerWatchers.remove(listener);
        }
        return () -> markerWatchers.remove(listener);
    }

    /// Reads the server-streaming marker feed until interrupted, reconnecting with bounded backoff
    /// when the API is unreachable or the stream ends.
    private void watchMarkers() {
        var retry = markerStreamRetry;
        while (!Thread.currentThread().isInterrupted()) {
            try {
                Iterator<TripMarkersReply> replies = stub.watchTripMarkers(TripMarkersRequest.getDefaultInstance());
                while (replies.hasNext()) {
                    publishMarkers(MarkerSnapshots.of(replies.next(), Instant.now()));
                    retry = markerStreamRetry;
                }
                log.info("Marker stream ended; reconnecting in {}", retry);
            } catch (StatusRuntimeException e) {
                if (Thread.currentThread().isInterrupted()) {
                    return;
                }
                log.warn("Marker stream failed ({}); reconnecting in {}", e.getStatus(), retry);
            } catch (RuntimeException e) {
                if (Thread.currentThread().isInterrupted()) {
                    return;
                }
                log.warn("Marker stream failed; reconnecting in {}", retry, e);
            }
            if (!sleep(retry)) {
                return;
            }
            retry = retry.multipliedBy(2).compareTo(MAX_STREAM_RETRY) > 0 ? MAX_STREAM_RETRY : retry.multipliedBy(2);
        }
    }

    private void publishMarkers(MarkerSnapshot snapshot) {
        latestMarkers = snapshot;
        for (var watcher : markerWatchers) {
            if (!deliver(watcher, snapshot)) {
                markerWatchers.remove(watcher);
            }
        }
    }

    private static boolean deliver(Consumer<MarkerSnapshot> watcher, MarkerSnapshot snapshot) {
        try {
            watcher.accept(snapshot);
            return true;
        } catch (RuntimeException e) {
            log.debug("Dropping a failed marker watcher", e);
            return false;
        }
    }

    private static boolean sleep(Duration duration) {
        try {
            Thread.sleep(duration);
            return true;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        }
    }

    /// The landing page's counts, health buckets and freshness, as the console's own snapshot. The
    /// reply is read here so no view or card has to know the protocol message.
    public OverviewSnapshot overview() {
        return OverviewSnapshots.of(
                call(() -> stub().getOverview(OverviewRequest.getDefaultInstance())), Instant.now());
    }

    public List<String> feedIds() {
        return call(
                () -> stub().listFeedIds(FeedIdsRequest.getDefaultInstance()).getFeedIdsList());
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
