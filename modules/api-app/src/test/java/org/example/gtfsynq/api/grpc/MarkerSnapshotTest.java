package org.example.gtfsynq.api.grpc;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Duration;
import java.util.ArrayList;
import org.example.gtfsynq.shared.protocol.query.TripMarkersReply;
import org.junit.jupiter.api.Test;

/// Covers the map's snapshot: one query per interval, a failed refresh keeps the previous snapshot,
/// and only a cold start fails.
class MarkerSnapshotTest {

    private final GtfsQueryGrpcServiceTest.CountingRepository repository =
            new GtfsQueryGrpcServiceTest.CountingRepository();

    private final SimpleMeterRegistry registry = new SimpleMeterRegistry();

    @Test
    void computesTheSnapshotOncePerInterval() {
        var snapshot = new MarkerSnapshot(repository, registry, Duration.ofSeconds(10));

        var first = snapshot.current();
        var second = snapshot.current();

        assertEquals(1, repository.calls, "a poll within the interval must reuse the snapshot");
        assertEquals(1, first.getItemsCount());
        assertEquals("10", second.getItems(0).getRouteShortName());
    }

    @Test
    void scheduledRefreshRecomputesEvenWithinTheInterval() {
        var snapshot = new MarkerSnapshot(repository, registry, Duration.ofSeconds(10));
        snapshot.current();

        snapshot.refreshScheduled();

        assertEquals(2, repository.calls, "the timer must refresh even before the snapshot is stale");
    }

    @Test
    void keepsThePreviousSnapshotWhenARefreshFails() {
        var snapshot = new MarkerSnapshot(repository, registry, Duration.ZERO);
        snapshot.refresh();
        repository.failing = true;

        var reply = snapshot.refresh();

        assertEquals(1, reply.getItemsCount(), "a failed refresh must not blank the map");
        assertEquals(2, repository.calls);
    }

    @Test
    void failsAColdStart() {
        var snapshot = new MarkerSnapshot(repository, registry, Duration.ofSeconds(10));
        repository.failing = true;

        assertThrows(IllegalStateException.class, snapshot::refresh);
    }

    @Test
    void aWatcherReceivesTheCurrentSnapshotAndEachRefresh() throws Exception {
        var snapshot = new MarkerSnapshot(repository, registry, Duration.ofSeconds(10));
        var seen = new ArrayList<TripMarkersReply>();

        try (var subscription = snapshot.watch(seen::add)) {
            assertEquals(1, seen.size(), "a new watcher gets the current snapshot immediately");
            assertEquals(1, repository.calls);

            snapshot.refreshScheduled();

            assertEquals(2, seen.size(), "a refresh is pushed to the watcher");
            assertEquals(2, repository.calls);
        }

        snapshot.refreshScheduled();
        assertEquals(2, seen.size(), "a closed watcher receives no further snapshots");
    }

    @Test
    void dropsAWatcherWhoseStreamFails() {
        var snapshot = new MarkerSnapshot(repository, registry, Duration.ofSeconds(10));
        var live = new ArrayList<TripMarkersReply>();
        snapshot.watch(reply -> {
            throw new IllegalStateException("stream closed");
        });
        snapshot.watch(live::add);

        snapshot.refreshScheduled();

        assertEquals(
                2,
                live.size(),
                "a failed watcher does not prevent the others from getting the initial and refreshed snapshots");
    }
}
