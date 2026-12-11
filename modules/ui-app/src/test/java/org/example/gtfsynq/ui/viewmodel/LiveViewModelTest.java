package org.example.gtfsynq.ui.viewmodel;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import org.example.gtfsynq.ui.viewmodel.LiveViewModel.Markers;
import org.junit.jupiter.api.Test;

class LiveViewModelTest {

    private static final Instant NOW = Instant.now();

    private final LiveViewModel viewModel = new LiveViewModel();

    @Test
    void theFirstLoadLocksTheMapWithProgress() {
        viewModel.beginLoad(true).orElseThrow();

        assertEquals(new MapLock.Loading(), lock());
        assertTrue(viewModel.locked().peek());
        assertTrue(viewModel.progressVisible().peek());
        assertFalse(viewModel.refreshVisible().peek());
    }

    @Test
    void aPollIsDroppedWhileALoadIsInFlight() {
        viewModel.beginLoad(true).orElseThrow();

        assertTrue(viewModel.beginLoad(false).isEmpty(), "a second load would stack on the gRPC call");
    }

    @Test
    void aSilentRefreshOfGoodMarkersLeavesTheMapOpen() {
        var request = viewModel.beginLoad(true).orElseThrow();
        viewModel.loaded(request, 1L, "[]", NOW);

        viewModel.beginLoad(false).orElseThrow();

        assertEquals(new MapLock.Open(), lock());
        assertFalse(viewModel.locked().peek());
    }

    @Test
    void freshMarkersWithNoLoadInFlightLeaveTheMapOpen() {
        var request = viewModel.beginLoad(true).orElseThrow();
        viewModel.loaded(request, 1L, "[]", NOW);

        assertEquals(new MapLock.Open(), lock());
    }

    @Test
    void markersThatAgedOutLockTheMap() {
        var request = viewModel.beginLoad(true).orElseThrow();
        viewModel.loaded(request, 1L, "[]", NOW.minus(Duration.ofMinutes(16)));

        assertEquals(new MapLock.Stale(15), lock());
        assertTrue(viewModel.locked().peek());
        assertTrue(viewModel.refreshVisible().peek());
        assertFalse(viewModel.progressVisible().peek());
    }

    @Test
    void aFailedFirstLoadLeavesTheMapUnavailable() {
        var request = viewModel.beginLoad(true).orElseThrow();

        viewModel.failed(request, "boom");

        assertEquals(new MapLock.Unavailable(), lock());
        assertTrue(viewModel.refreshVisible().peek());
    }

    @Test
    void aFailedRefreshKeepsTheLastGoodMarkersOnScreen() {
        var request = viewModel.beginLoad(true).orElseThrow();
        viewModel.loaded(request, 1L, "[payload]", NOW.minus(Duration.ofMinutes(16)));
        var retry = viewModel.beginLoad(false).orElseThrow();

        viewModel.failed(retry, "boom");

        assertEquals(
                "[payload]",
                Markers.payload(viewModel.markers().peek()).orElseThrow().json());
        assertEquals(new MapLock.Stale(15), lock(), "a failure must not unlock markers that aged out");
    }

    @Test
    void anUnchangedPayloadIsNotPushedAgain() {
        var request = viewModel.beginLoad(true).orElseThrow();
        assertFalse(viewModel.sameAsShown(1L), "nothing has been shown yet");

        assertEquals(Optional.of("[]"), viewModel.loaded(request, 1L, "[]", NOW));
        assertTrue(viewModel.sameAsShown(1L));

        var poll = viewModel.beginLoad(false).orElseThrow();
        assertTrue(
                viewModel.loaded(poll, 1L, null, NOW.plusSeconds(60)).isEmpty(),
                "the multi-megabyte payload must not be pushed again for unchanged content");
        assertEquals(
                "[]", Markers.payload(viewModel.markers().peek()).orElseThrow().json());
    }

    @Test
    void anAnswerToAnOlderLoadIsIgnored() {
        var first = viewModel.beginLoad(true).orElseThrow();
        viewModel.failed(first, "boom");
        var second = viewModel.beginLoad(false).orElseThrow();

        viewModel.loaded(first, 7L, "[stale]", NOW);

        assertEquals(new MapLock.Loading(), lock(), "the newer load must stay in charge");
        assertTrue(Markers.payload(viewModel.markers().peek()).isEmpty());
        assertTrue(viewModel.loaded(second, 8L, "[fresh]", NOW).isPresent());
    }

    @Test
    void eachDistinctFailureIsReportedOnce() {
        var first = viewModel.beginLoad(true).orElseThrow();
        assertEquals(Optional.of("boom"), viewModel.failed(first, "boom"));

        var second = viewModel.beginLoad(false).orElseThrow();
        assertTrue(viewModel.failed(second, "boom").isEmpty(), "polling repeats the same failure");

        var third = viewModel.beginLoad(false).orElseThrow();
        assertEquals(Optional.of("other"), viewModel.failed(third, "other"));
    }

    @Test
    void aSuccessfulLoadClearsTheReportedFailure() {
        var failed = viewModel.beginLoad(true).orElseThrow();
        viewModel.failed(failed, "boom");
        var loaded = viewModel.beginLoad(false).orElseThrow();
        viewModel.loaded(loaded, 1L, "[]", NOW);

        var again = viewModel.beginLoad(false).orElseThrow();

        assertEquals(Optional.of("boom"), viewModel.failed(again, "boom"), "a fresh failure is worth reporting");
    }

    private MapLock lock() {
        return viewModel.mapLock().peek();
    }
}
