package org.example.gtfsynq.ui.viewmodel;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Instant;
import org.example.gtfsynq.ui.format.MarkerRules;
import org.junit.jupiter.api.Test;

class MapLockTest {

    private static final Instant NOW = Instant.parse("2026-01-01T12:00:00Z");

    @Test
    void theFirstLoadLocksTheMapWithProgress() {
        assertEquals(new MapLock.Loading(), MapLock.of(true, true, null, false, NOW));
    }

    @Test
    void aManualRefreshOfGoodMarkersLocksTheMapWithProgress() {
        assertEquals(new MapLock.Loading(), MapLock.of(true, true, NOW, true, NOW));
    }

    @Test
    void aPollThatRefreshesGoodMarkersStaysSilent() {
        assertEquals(new MapLock.Open(), MapLock.of(false, true, NOW, true, NOW));
    }

    @Test
    void freshMarkersWithNoLoadInFlightLeaveTheMapOpen() {
        assertEquals(new MapLock.Open(), MapLock.of(false, false, NOW, true, NOW));
    }

    @Test
    void markersThatAgedOutLockTheMap() {
        var stale = NOW.minus(MarkerRules.MAX_MARKER_AGE).minusSeconds(1);

        assertEquals(new MapLock.Stale(15), MapLock.of(false, false, stale, true, NOW));
    }

    @Test
    void aSilentRefreshDoesNotHideMarkersThatAgedOut() {
        var stale = NOW.minus(MarkerRules.MAX_MARKER_AGE).minusSeconds(1);

        assertEquals(new MapLock.Stale(15), MapLock.of(false, true, stale, true, NOW));
    }

    @Test
    void aFirstLoadThatFailedLeavesTheMapUnavailable() {
        assertEquals(new MapLock.Unavailable(), MapLock.of(false, false, null, false, NOW));
    }

    @Test
    void onlyAnOpenMapIsInteractive() {
        assertFalse(new MapLock.Open().locked());
        assertTrue(new MapLock.Loading().locked());
        assertTrue(new MapLock.Stale(15).locked());
        assertTrue(new MapLock.Unavailable().locked());
    }
}
