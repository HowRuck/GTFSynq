package org.example.gtfsynq.ui.viewmodel;

import static org.assertj.core.api.Assertions.*;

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

        assertThat(lock()).isEqualTo(new MapLock.Loading());
        assertThat(viewModel.locked().peek()).isTrue();
        assertThat(viewModel.progressVisible().peek()).isTrue();
        assertThat(viewModel.refreshVisible().peek()).isFalse();
    }

    @Test
    void aPollIsDroppedWhileALoadIsInFlight() {
        viewModel.beginLoad(true).orElseThrow();

        assertThat(viewModel.beginLoad(false).isEmpty())
                .as("a second load would stack on the gRPC call")
                .isTrue();
    }

    @Test
    void aSilentRefreshOfGoodMarkersLeavesTheMapOpen() {
        var request = viewModel.beginLoad(true).orElseThrow();
        viewModel.loaded(request, 1L, "[]", NOW);

        viewModel.beginLoad(false).orElseThrow();

        assertThat(lock()).isEqualTo(new MapLock.Open());
        assertThat(viewModel.locked().peek()).isFalse();
    }

    @Test
    void freshMarkersWithNoLoadInFlightLeaveTheMapOpen() {
        var request = viewModel.beginLoad(true).orElseThrow();
        viewModel.loaded(request, 1L, "[]", NOW);

        assertThat(lock()).isEqualTo(new MapLock.Open());
    }

    @Test
    void markersThatAgedOutLockTheMap() {
        var request = viewModel.beginLoad(true).orElseThrow();
        viewModel.loaded(request, 1L, "[]", NOW.minus(Duration.ofMinutes(16)));

        assertThat(lock()).isEqualTo(new MapLock.Stale(15));
        assertThat(viewModel.locked().peek()).isTrue();
        assertThat(viewModel.refreshVisible().peek()).isTrue();
        assertThat(viewModel.progressVisible().peek()).isFalse();
    }

    @Test
    void aFailedFirstLoadLeavesTheMapUnavailable() {
        var request = viewModel.beginLoad(true).orElseThrow();

        viewModel.failed(request, "boom");

        assertThat(lock()).isEqualTo(new MapLock.Unavailable());
        assertThat(viewModel.refreshVisible().peek()).isTrue();
    }

    @Test
    void aFailedRefreshKeepsTheLastGoodMarkersOnScreen() {
        var request = viewModel.beginLoad(true).orElseThrow();
        viewModel.loaded(request, 1L, "[payload]", NOW.minus(Duration.ofMinutes(16)));
        var retry = viewModel.beginLoad(false).orElseThrow();

        viewModel.failed(retry, "boom");

        assertThat(Markers.payload(viewModel.markers().peek()).orElseThrow().json())
                .isEqualTo("[payload]");
        assertThat(lock()).as("a failure must not unlock markers that aged out").isEqualTo(new MapLock.Stale(15));
    }

    @Test
    void anUnchangedPayloadIsNotPushedAgain() {
        var request = viewModel.beginLoad(true).orElseThrow();
        assertThat(viewModel.sameAsShown(1L)).as("nothing has been shown yet").isFalse();

        assertThat(viewModel.loaded(request, 1L, "[]", NOW)).isEqualTo(Optional.of("[]"));
        assertThat(viewModel.sameAsShown(1L)).isTrue();

        var poll = viewModel.beginLoad(false).orElseThrow();
        assertThat(viewModel.loaded(poll, 1L, null, NOW.plusSeconds(60)).isEmpty())
                .as("the multi-megabyte payload must not be pushed again for unchanged content")
                .isTrue();
        assertThat(Markers.payload(viewModel.markers().peek()).orElseThrow().json())
                .isEqualTo("[]");
    }

    @Test
    void anAnswerToAnOlderLoadIsIgnored() {
        var first = viewModel.beginLoad(true).orElseThrow();
        viewModel.failed(first, "boom");
        var second = viewModel.beginLoad(false).orElseThrow();

        viewModel.loaded(first, 7L, "[stale]", NOW);

        assertThat(lock()).as("the newer load must stay in charge").isEqualTo(new MapLock.Loading());
        assertThat(Markers.payload(viewModel.markers().peek()).isEmpty()).isTrue();
        assertThat(viewModel.loaded(second, 8L, "[fresh]", NOW).isPresent()).isTrue();
    }

    @Test
    void eachDistinctFailureIsReportedOnce() {
        var first = viewModel.beginLoad(true).orElseThrow();
        assertThat(viewModel.failed(first, "boom")).isEqualTo(Optional.of("boom"));

        var second = viewModel.beginLoad(false).orElseThrow();
        assertThat(viewModel.failed(second, "boom").isEmpty())
                .as("polling repeats the same failure")
                .isTrue();

        var third = viewModel.beginLoad(false).orElseThrow();
        assertThat(viewModel.failed(third, "other")).isEqualTo(Optional.of("other"));
    }

    @Test
    void aSuccessfulLoadClearsTheReportedFailure() {
        var failed = viewModel.beginLoad(true).orElseThrow();
        viewModel.failed(failed, "boom");
        var loaded = viewModel.beginLoad(false).orElseThrow();
        viewModel.loaded(loaded, 1L, "[]", NOW);

        var again = viewModel.beginLoad(false).orElseThrow();

        assertThat(viewModel.failed(again, "boom"))
                .as("a fresh failure is worth reporting")
                .isEqualTo(Optional.of("boom"));
    }

    private MapLock lock() {
        return viewModel.mapLock().peek();
    }
}
