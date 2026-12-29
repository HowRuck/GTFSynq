package org.example.gtfsynq.api.grpc;

import static org.assertj.core.api.Assertions.*;

import io.grpc.stub.StreamObserver;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.example.gtfsynq.api.backend.BackendContext;
import org.example.gtfsynq.api.backend.BackendRouter;
import org.example.gtfsynq.api.dto.TripMarkerDto;
import org.example.gtfsynq.api.dto.TripUpdateDto;
import org.example.gtfsynq.api.observability.ShadowReadMetrics;
import org.example.gtfsynq.api.repository.ClickHouseQueryRepository;
import org.example.gtfsynq.api.repository.GtfsQueryRepository;
import org.example.gtfsynq.shared.protocol.query.TripMarkersReply;
import org.example.gtfsynq.shared.protocol.query.TripMarkersRequest;
import org.example.gtfsynq.shared.protocol.query.TripUpdate;
import org.example.gtfsynq.shared.protocol.query.TripUpdateRequest;
import org.junit.jupiter.api.Test;

class GtfsQueryGrpcServiceTest {

    private final CountingRepository repository = new CountingRepository();
    private final BackendRouter router = newRouter(repository, new EmptyClickHouse());
    private final MarkerSnapshot markers =
            new MarkerSnapshot(router, new SimpleMeterRegistry(), Duration.ofSeconds(10));
    private final GtfsQueryGrpcService service = new GtfsQueryGrpcService(router, markers);

    @Test
    void servesTheMarkerSnapshotFromTheCache() {
        var first = call(service);
        var second = call(service);

        assertThat(repository.calls)
                .as("a second poll within ten seconds must reuse the snapshot")
                .isEqualTo(1);
        assertThat(first.getItemsCount()).isEqualTo(1);
        assertThat(second.getItems(0).getRouteShortName()).isEqualTo("10");
    }

    @Test
    void streamsTheCurrentSnapshotAndEachRefresh() {
        var replies = new ArrayList<TripMarkersReply>();
        service.watchTripMarkers(TripMarkersRequest.getDefaultInstance(), new StreamObserver<TripMarkersReply>() {
            @Override
            public void onNext(TripMarkersReply value) {
                replies.add(value);
            }

            @Override
            public void onError(Throwable failure) {
                throw new AssertionError(failure);
            }

            @Override
            public void onCompleted() {}
        });

        assertThat(replies.size())
                .as("a watcher receives the current snapshot on subscribe")
                .isEqualTo(1);
        assertThat(replies.getFirst().getItemsCount()).isEqualTo(1);

        markers.refreshScheduled();

        assertThat(replies.size())
                .as("each refreshed snapshot is streamed to the watcher")
                .isEqualTo(2);
    }

    @Test
    void servesOneTripUpdateById() {
        var replies = new ArrayList<TripUpdate>();
        service.getTripUpdate(
                TripUpdateRequest.newBuilder().setTripUpdateId(7).build(), new StreamObserver<TripUpdate>() {
                    @Override
                    public void onNext(TripUpdate value) {
                        replies.add(value);
                    }

                    @Override
                    public void onError(Throwable failure) {
                        throw new AssertionError(failure);
                    }

                    @Override
                    public void onCompleted() {}
                });

        assertThat(replies.size()).isEqualTo(1);
        assertThat(replies.getFirst().getTripUpdateId()).isEqualTo(7);
        assertThat(replies.getFirst().getTripShortName()).isEqualTo("Trip 1");
    }

    private TripMarkersReply call() {
        return call(service);
    }

    private static TripMarkersReply call(GtfsQueryGrpcService service) {
        var replies = new ArrayList<TripMarkersReply>();
        service.listTripMarkers(TripMarkersRequest.getDefaultInstance(), new StreamObserver<TripMarkersReply>() {
            @Override
            public void onNext(TripMarkersReply value) {
                replies.add(value);
            }

            @Override
            public void onError(Throwable failure) {
                throw new AssertionError(failure);
            }

            @Override
            public void onCompleted() {}
        });
        return replies.getFirst();
    }

    /// Builds the router the gRPC classes now require: the given Postgres fake plus an empty
    /// ClickHouse fake, with no request context so the configured default backend wins and
    /// shadow reads stay off.
    static BackendRouter newRouter(GtfsQueryRepository postgres, ClickHouseQueryRepository clickHouse) {
        return new BackendRouter(
                postgres,
                clickHouse,
                new BackendContext("postgres"),
                new ShadowReadMetrics(new SimpleMeterRegistry()),
                "postgres",
                false,
                true);
    }

    /// The ClickHouse side of the A/B router in tests: the per-backend marker refresh calls it
    /// on every scheduled run, so it answers an empty marker list without a database.
    static final class EmptyClickHouse extends ClickHouseQueryRepository {

        EmptyClickHouse() {
            super(null, Duration.ofMinutes(5));
        }

        @Override
        public List<TripMarkerDto> liveTripMarkers() {
            return List.of();
        }
    }

    /// Counts queries; only the marker query is exercised by this test.
    static final class CountingRepository extends GtfsQueryRepository {

        int calls;

        boolean failing;

        CountingRepository() {
            super(null, Duration.ofMinutes(5));
        }

        @Override
        public List<TripMarkerDto> liveTripMarkers() {
            calls++;
            if (failing) {
                throw new IllegalStateException("query timed out");
            }
            return List.of(
                    new TripMarkerDto(7, 52.5, 13.4, "10", "Trip 1", "route-id", "trip-id", 3, "Central", 120, null));
        }

        @Override
        public Optional<TripUpdateDto> liveTripUpdate(long tripUpdateId) {
            return Optional.of(new TripUpdateDto(
                    tripUpdateId,
                    "feed",
                    OffsetDateTime.parse("2026-10-23T10:00:00Z"),
                    OffsetDateTime.parse("2026-10-23T10:01:00Z"),
                    null,
                    "trip-id",
                    "route-id",
                    null,
                    null,
                    2,
                    60,
                    "Trip 1",
                    "10",
                    "Central",
                    "Agency",
                    3,
                    null,
                    null,
                    null,
                    null,
                    null));
        }
    }
}
