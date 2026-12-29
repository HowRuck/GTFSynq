package org.example.gtfsynq.api.grpc;

import io.grpc.Status;
import io.grpc.StatusRuntimeException;
import io.grpc.stub.ServerCallStreamObserver;
import io.grpc.stub.StreamObserver;
import io.quarkus.grpc.GrpcService;
import io.smallrye.common.annotation.Blocking;
import jakarta.inject.Inject;
import java.time.Instant;
import java.util.function.Supplier;
import org.example.gtfsynq.api.repository.GtfsQueryRepository;
import org.example.gtfsynq.api.repository.OverviewQueryRepository;
import org.example.gtfsynq.api.repository.StaticQueryRepository;
import org.example.gtfsynq.shared.protocol.query.AgencyNamesReply;
import org.example.gtfsynq.shared.protocol.query.AgencyNamesRequest;
import org.example.gtfsynq.shared.protocol.query.FeedIdsReply;
import org.example.gtfsynq.shared.protocol.query.FeedIdsRequest;
import org.example.gtfsynq.shared.protocol.query.GtfsQueryServiceGrpc;
import org.example.gtfsynq.shared.protocol.query.OverviewReply;
import org.example.gtfsynq.shared.protocol.query.OverviewRequest;
import org.example.gtfsynq.shared.protocol.query.RoutesReply;
import org.example.gtfsynq.shared.protocol.query.RoutesRequest;
import org.example.gtfsynq.shared.protocol.query.StaticFeedsReply;
import org.example.gtfsynq.shared.protocol.query.StaticFeedsRequest;
import org.example.gtfsynq.shared.protocol.query.StationBoardReply;
import org.example.gtfsynq.shared.protocol.query.StationBoardRequest;
import org.example.gtfsynq.shared.protocol.query.StopClustersReply;
import org.example.gtfsynq.shared.protocol.query.StopClustersRequest;
import org.example.gtfsynq.shared.protocol.query.StopTimeUpdatesReply;
import org.example.gtfsynq.shared.protocol.query.StopTimeUpdatesRequest;
import org.example.gtfsynq.shared.protocol.query.StopsReply;
import org.example.gtfsynq.shared.protocol.query.StopsRequest;
import org.example.gtfsynq.shared.protocol.query.TripMarkersReply;
import org.example.gtfsynq.shared.protocol.query.TripMarkersRequest;
import org.example.gtfsynq.shared.protocol.query.TripUpdate;
import org.example.gtfsynq.shared.protocol.query.TripUpdateRequest;
import org.example.gtfsynq.shared.protocol.query.TripUpdatesReply;
import org.example.gtfsynq.shared.protocol.query.TripUpdatesRequest;
import org.example.gtfsynq.shared.protocol.query.TripsReply;
import org.example.gtfsynq.shared.protocol.query.TripsRequest;

/// gRPC facade over the read-only query repository.
///
/// The methods block on JDBC, so the service is annotated {@link Blocking} and runs on a worker
/// thread instead of the Vert.x event loop.
@GrpcService
@Blocking
public class GtfsQueryGrpcService extends GtfsQueryServiceGrpc.GtfsQueryServiceImplBase {

    /// The marker reply is large and several console sessions watch it, so it is computed in the
    /// background and served from memory to both unary readers and streaming watchers.
    private final MarkerSnapshot markers;

    private final GtfsQueryRepository repository;

    private final OverviewQueryRepository overviewRepository;

    private final StaticQueryRepository staticRepository;

    @Inject
    public GtfsQueryGrpcService(
            GtfsQueryRepository repository,
            OverviewQueryRepository overviewRepository,
            StaticQueryRepository staticRepository,
            MarkerSnapshot markers) {
        this.repository = repository;
        this.overviewRepository = overviewRepository;
        this.staticRepository = staticRepository;
        this.markers = markers;
    }

    @Override
    public void getOverview(OverviewRequest request, StreamObserver<OverviewReply> observer) {
        unary(observer, () -> GtfsQueryMapper.toReply(overviewRepository.overview()));
    }

    @Override
    public void listFeedIds(FeedIdsRequest request, StreamObserver<FeedIdsReply> observer) {
        unary(
                observer,
                () -> FeedIdsReply.newBuilder()
                        .addAllFeedIds(overviewRepository.feedIds())
                        .build());
    }

    @Override
    public void listAgencyNames(AgencyNamesRequest request, StreamObserver<AgencyNamesReply> observer) {
        unary(
                observer,
                () -> AgencyNamesReply.newBuilder()
                        .addAllAgencyNames(
                                staticRepository.agencyNames(request.hasFeedId() ? request.getFeedId() : null))
                        .build());
    }

    @Override
    public void listStaticFeeds(StaticFeedsRequest request, StreamObserver<StaticFeedsReply> observer) {
        unary(
                observer,
                () -> GtfsQueryMapper.staticFeedsReply(staticRepository.staticFeeds(
                        request.getPage(),
                        request.getSize(),
                        request.getIncludeRealtime(),
                        request.hasFeedId() ? request.getFeedId() : null,
                        request.hasSearch() ? request.getSearch() : null,
                        request.hasKind() ? request.getKind() : null,
                        request.getSort(),
                        request.getDirection())));
    }

    @Override
    public void listRoutes(RoutesRequest request, StreamObserver<RoutesReply> observer) {
        unary(
                observer,
                () -> GtfsQueryMapper.routesReply(staticRepository.routes(
                        request.getFeedId(),
                        request.getSearch(),
                        request.hasRouteType() ? request.getRouteType() : null,
                        request.getPage(),
                        request.getSize(),
                        request.getSort(),
                        request.getDirection())));
    }

    @Override
    public void listStops(StopsRequest request, StreamObserver<StopsReply> observer) {
        unary(
                observer,
                () -> GtfsQueryMapper.stopsReply(staticRepository.stops(
                        request.getFeedId(),
                        request.getSearch(),
                        request.hasLocationType() ? request.getLocationType() : null,
                        request.getPage(),
                        request.getSize(),
                        request.getSort(),
                        request.getDirection())));
    }

    @Override
    public void listStopClusters(StopClustersRequest request, StreamObserver<StopClustersReply> observer) {
        unary(
                observer,
                () -> GtfsQueryMapper.stopClustersReply(staticRepository.stopClusters(
                        request.getFeedId(),
                        request.getSearch(),
                        request.hasMinMemberCount() ? request.getMinMemberCount() : null,
                        request.hasMaxMemberCount() ? request.getMaxMemberCount() : null,
                        request.hasMinFeedCount() ? request.getMinFeedCount() : null,
                        request.getStationLevel(),
                        request.getPage(),
                        request.getSize(),
                        request.getSort(),
                        request.getDirection())));
    }

    @Override
    public void listTrips(TripsRequest request, StreamObserver<TripsReply> observer) {
        unary(
                observer,
                () -> GtfsQueryMapper.tripsReply(staticRepository.trips(
                        request.getFeedId(),
                        request.getSearch(),
                        request.hasDirectionId() ? request.getDirectionId() : null,
                        request.getPage(),
                        request.getSize(),
                        request.getSort(),
                        request.getDirection())));
    }

    @Override
    public void listTripUpdates(TripUpdatesRequest request, StreamObserver<TripUpdatesReply> observer) {
        unary(
                observer,
                () -> GtfsQueryMapper.tripUpdatesReply(repository.liveTripUpdates(
                        request.getFeedId(),
                        request.getSearch(),
                        request.hasAgency() ? request.getAgency() : null,
                        request.hasRoute() ? request.getRoute() : null,
                        request.hasRouteType() ? request.getRouteType() : null,
                        request.getPage(),
                        request.getSize(),
                        request.getSort(),
                        request.getDirection(),
                        request.getCount())));
    }

    @Override
    public void getTripUpdate(TripUpdateRequest request, StreamObserver<TripUpdate> observer) {
        unary(
                observer,
                () -> repository
                        .liveTripUpdate(request.getTripUpdateId())
                        .map(GtfsQueryMapper::tripUpdate)
                        .orElseThrow(() -> Status.NOT_FOUND
                                .withDescription("Trip update " + request.getTripUpdateId() + " is no longer live")
                                .asRuntimeException()));
    }

    @Override
    public void listTripMarkers(TripMarkersRequest request, StreamObserver<TripMarkersReply> observer) {
        unary(observer, () -> markers.current());
    }

    /// Keeps the stream open and forwards every refreshed marker snapshot, starting with the
    /// current one, so the console can push map updates without polling.
    ///
    /// The subscription stays open for the stream's lifetime and is closed by the cancel handler,
    /// not by try-with-resources, so the resource warning is suppressed on the method.
    @Override
    @SuppressWarnings("AutoCloseableResource")
    public void watchTripMarkers(TripMarkersRequest request, StreamObserver<TripMarkersReply> observer) {
        AutoCloseable subscription;
        try {
            subscription = markers.watch(observer::onNext);
        } catch (RuntimeException e) {
            observer.onError(
                    Status.INTERNAL.withDescription(describe(e)).withCause(e).asRuntimeException());
            return;
        }
        if (observer instanceof ServerCallStreamObserver<TripMarkersReply> server) {
            server.setOnCancelHandler(() -> closeQuietly(subscription));
        }
    }

    private static void closeQuietly(AutoCloseable subscription) {
        try {
            subscription.close();
        } catch (Exception ignored) {
            // The stream is already gone; closing only unregisters the watcher.
        }
    }

    @Override
    public void listStopTimeUpdates(StopTimeUpdatesRequest request, StreamObserver<StopTimeUpdatesReply> observer) {
        unary(
                observer,
                () -> GtfsQueryMapper.stopTimeUpdatesReply(repository.liveStopTimeUpdates(request.getTripUpdateId())));
    }

    @Override
    public void getStationBoard(StationBoardRequest request, StreamObserver<StationBoardReply> observer) {
        unary(
                observer,
                () -> GtfsQueryMapper.stationBoardReply(repository.stationBoard(
                        request.getStopUid(),
                        request.getDirection(),
                        instant(request.getFrom()),
                        instant(request.getTo()),
                        request.getLimit())));
    }

    private static Instant instant(com.google.protobuf.Timestamp value) {
        return Instant.ofEpochSecond(value.getSeconds(), value.getNanos());
    }

    /// Runs a blocking JDBC query and surfaces failures as a gRPC error instead of dropping the
    /// stream.
    private static <T> void unary(StreamObserver<T> observer, Supplier<T> query) {
        try {
            observer.onNext(query.get());
            observer.onCompleted();
        } catch (StatusRuntimeException e) {
            // A query can choose its own status, for example NOT_FOUND for a row that just expired.
            observer.onError(e);
        } catch (RuntimeException e) {
            observer.onError(
                    Status.INTERNAL.withDescription(describe(e)).withCause(e).asRuntimeException());
        }
    }

    /// The exception's message followed by each cause's first line, so a wrapped SQL failure
    /// carries the Postgres error text instead of stopping at "Failed to query GTFS data".
    private static String describe(Throwable e) {
        var message = new StringBuilder(e.getMessage() == null ? "Query failed" : e.getMessage());
        for (var cause = e.getCause(); cause != null; cause = cause.getCause()) {
            var detail = cause.getMessage();
            if (detail != null && !detail.isBlank()) {
                message.append(": ")
                        .append(detail.lines().findFirst().orElse("").strip());
            }
        }
        return message.toString();
    }
}
