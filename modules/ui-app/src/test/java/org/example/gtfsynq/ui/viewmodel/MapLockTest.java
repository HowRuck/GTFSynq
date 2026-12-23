package org.example.gtfsynq.ui.viewmodel;

import static org.assertj.core.api.Assertions.*;

import java.time.Instant;
import org.example.gtfsynq.ui.format.MarkerRules;
import org.junit.jupiter.api.Test;

class MapLockTest {

    private static final Instant NOW = Instant.parse("2026-01-01T12:00:00Z");

    @Test
    void theFirstLoadLocksTheMapWithProgress() {
        assertThat(MapLock.of(true, true, null, false, NOW)).isEqualTo(new MapLock.Loading());
    }

    @Test
    void aManualRefreshOfGoodMarkersLocksTheMapWithProgress() {
        assertThat(MapLock.of(true, true, NOW, true, NOW)).isEqualTo(new MapLock.Loading());
    }

    @Test
    void aPollThatRefreshesGoodMarkersStaysSilent() {
        assertThat(MapLock.of(false, true, NOW, true, NOW)).isEqualTo(new MapLock.Open());
    }

    @Test
    void freshMarkersWithNoLoadInFlightLeaveTheMapOpen() {
        assertThat(MapLock.of(false, false, NOW, true, NOW)).isEqualTo(new MapLock.Open());
    }

    @Test
    void markersThatAgedOutLockTheMap() {
        var stale = NOW.minus(MarkerRules.MAX_MARKER_AGE).minusSeconds(1);

        assertThat(MapLock.of(false, false, stale, true, NOW)).isEqualTo(new MapLock.Stale(15));
    }

    @Test
    void aSilentRefreshDoesNotHideMarkersThatAgedOut() {
        var stale = NOW.minus(MarkerRules.MAX_MARKER_AGE).minusSeconds(1);

        assertThat(MapLock.of(false, true, stale, true, NOW)).isEqualTo(new MapLock.Stale(15));
    }

    @Test
    void aFirstLoadThatFailedLeavesTheMapUnavailable() {
        assertThat(MapLock.of(false, false, null, false, NOW)).isEqualTo(new MapLock.Unavailable());
    }

    @Test
    void onlyAnOpenMapIsInteractive() {
        assertThat(new MapLock.Open().locked()).isFalse();
        assertThat(new MapLock.Loading().locked()).isTrue();
        assertThat(new MapLock.Stale(15).locked()).isTrue();
        assertThat(new MapLock.Unavailable().locked()).isTrue();
    }
}
