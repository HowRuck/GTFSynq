package org.example.gtfsynq.api.grpc;

import static org.assertj.core.api.Assertions.*;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Duration;
import java.util.ArrayList;
import org.example.gtfsynq.api.backend.Backend;
import org.example.gtfsynq.api.backend.BackendRouter;
import org.example.gtfsynq.shared.protocol.query.TripMarkersReply;
import org.junit.jupiter.api.Test;

/// Covers the map's snapshot: one query per interval, a failed refresh keeps the previous snapshot,
/// and only a cold start fails.
class MarkerSnapshotTest {

    private final GtfsQueryGrpcServiceTest.CountingRepository repository =
            new GtfsQueryGrpcServiceTest.CountingRepository();

    private final BackendRouter router =
            GtfsQueryGrpcServiceTest.newRouter(repository, new GtfsQueryGrpcServiceTest.EmptyClickHouse());

    private final SimpleMeterRegistry registry = new SimpleMeterRegistry();

    @Test
    void computesTheSnapshotOncePerInterval() {
        var snapshot = new MarkerSnapshot(router, registry, Duration.ofSeconds(10));

        var first = snapshot.current(Backend.POSTGRES);
        var second = snapshot.current(Backend.POSTGRES);

        assertThat(repository.calls)
                .as("a poll within the interval must reuse the snapshot")
                .isEqualTo(1);
        assertThat(first.getItemsCount()).isEqualTo(1);
        assertThat(second.getItems(0).getRouteShortName()).isEqualTo("10");
    }

    @Test
    void scheduledRefreshRecomputesEvenWithinTheInterval() {
        var snapshot = new MarkerSnapshot(router, registry, Duration.ofSeconds(10));
        snapshot.current(Backend.POSTGRES);

        snapshot.refreshScheduled();

        assertThat(repository.calls)
                .as("the timer must refresh even before the snapshot is stale")
                .isEqualTo(2);
    }

    @Test
    void keepsThePreviousSnapshotWhenARefreshFails() {
        var snapshot = new MarkerSnapshot(router, registry, Duration.ZERO);
        snapshot.refresh(Backend.POSTGRES);
        repository.failing = true;

        var reply = snapshot.refresh(Backend.POSTGRES);

        assertThat(reply.getItemsCount())
                .as("a failed refresh must not blank the map")
                .isEqualTo(1);
        assertThat(repository.calls).isEqualTo(2);
    }

    @Test
    void failsAColdStart() {
        var snapshot = new MarkerSnapshot(router, registry, Duration.ofSeconds(10));
        repository.failing = true;

        assertThatThrownBy(() -> snapshot.refresh(Backend.POSTGRES)).isInstanceOf(IllegalStateException.class);
    }

    @Test
    void aWatcherReceivesTheCurrentSnapshotAndEachRefresh() throws Exception {
        var snapshot = new MarkerSnapshot(router, registry, Duration.ofSeconds(10));
        var seen = new ArrayList<TripMarkersReply>();

        try (var subscription = snapshot.watch(Backend.POSTGRES, seen::add)) {
            assertThat(seen.size())
                    .as("a new watcher gets the current snapshot immediately")
                    .isEqualTo(1);
            assertThat(repository.calls).isEqualTo(1);

            snapshot.refreshScheduled();

            assertThat(seen.size()).as("a refresh is pushed to the watcher").isEqualTo(2);
            assertThat(repository.calls).isEqualTo(2);
        }

        snapshot.refreshScheduled();
        assertThat(seen.size())
                .as("a closed watcher receives no further snapshots")
                .isEqualTo(2);
    }

    @Test
    void dropsAWatcherWhoseStreamFails() {
        var snapshot = new MarkerSnapshot(router, registry, Duration.ofSeconds(10));
        var live = new ArrayList<TripMarkersReply>();
        snapshot.watch(Backend.POSTGRES, reply -> {
            throw new IllegalStateException("stream closed");
        });
        snapshot.watch(Backend.POSTGRES, live::add);

        snapshot.refreshScheduled();

        assertThat(live.size())
                .as("a failed watcher does not prevent the others from getting the initial and refreshed snapshots")
                .isEqualTo(2);
    }
}
