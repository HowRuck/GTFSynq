package org.example.gtfsynq.ui.format;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Instant;
import java.util.List;
import org.example.gtfsynq.shared.protocol.query.TripMarker;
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
        var first = List.of(marker(3, "10", "Trip 1"));
        var again = List.of(marker(3, "10", "Trip 1"));
        var changed = List.of(marker(3, "10", "Trip 2"));

        assertEquals(MarkerRules.fingerprint(first), MarkerRules.fingerprint(again));
        assertNotEquals(MarkerRules.fingerprint(first), MarkerRules.fingerprint(changed));
    }

    @Test
    void anEmptySnapshotHasAStableFingerprint() {
        assertEquals(MarkerRules.fingerprint(List.of()), MarkerRules.fingerprint(List.of()));
    }

    private static TripMarker marker(int routeType, String routeShortName, String tripShortName) {
        return TripMarker.newBuilder()
                .setLat(52.5)
                .setLon(13.4)
                .setRouteType(routeType)
                .setRouteShortName(routeShortName)
                .setTripShortName(tripShortName)
                .setTripUpdateId(7)
                .build();
    }
}
