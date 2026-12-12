package org.example.gtfsynq.ui.format;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Instant;
import java.util.List;
import org.example.gtfsynq.ui.data.TripPosition;
import org.junit.jupiter.api.Test;

class MarkerRulesTest {

    @Test
    void markersOlderThanFifteenMinutesAreStale() {
        var now = Instant.parse("2026-01-01T12:00:00Z");

        assertFalse(MarkerRules.isStale(null, now));
        assertFalse(MarkerRules.isStale(now.minusSeconds(15 * 60), now));
        assertTrue(MarkerRules.isStale(now.minusSeconds(15 * 60 + 1), now));
    }

    @Test
    void fingerprintsRawSnapshotsByContent() {
        var first = List.of(position(3, "10", "Trip 1"));
        var again = List.of(position(3, "10", "Trip 1"));
        var changed = List.of(position(3, "10", "Trip 2"));

        assertEquals(MarkerRules.fingerprint(first), MarkerRules.fingerprint(again));
        assertNotEquals(MarkerRules.fingerprint(first), MarkerRules.fingerprint(changed));
    }

    @Test
    void aChangedPositionChangesTheFingerprint() {
        var here = position(3, "10", "Trip 1");
        var there = new TripPosition(
                here.latitude() + 0.001,
                here.longitude(),
                here.routeId(),
                here.routeShortName(),
                here.routeType(),
                here.tripId(),
                here.tripShortName(),
                here.stopName(),
                here.delaySeconds(),
                here.reachedAt(),
                here.tripUpdateId());

        assertNotEquals(
                MarkerRules.fingerprint(List.of(here)),
                MarkerRules.fingerprint(List.of(there)),
                "a trip that moved must repaint the map");
    }

    @Test
    void anEmptySnapshotHasAStableFingerprint() {
        assertEquals(MarkerRules.fingerprint(List.of()), MarkerRules.fingerprint(List.of()));
    }

    private static TripPosition position(int routeType, String routeShortName, String tripShortName) {
        return new TripPosition(
                52.5, 13.4, null, routeShortName, routeType, null, tripShortName, null, null, null, 7);
    }
}
