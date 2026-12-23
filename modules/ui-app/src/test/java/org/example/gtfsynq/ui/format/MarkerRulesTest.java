package org.example.gtfsynq.ui.format;

import static org.assertj.core.api.Assertions.*;

import java.time.Instant;
import java.util.List;
import org.example.gtfsynq.ui.data.TripPosition;
import org.junit.jupiter.api.Test;

class MarkerRulesTest {

    @Test
    void markersOlderThanFifteenMinutesAreStale() {
        var now = Instant.parse("2026-01-01T12:00:00Z");

        assertThat(MarkerRules.isStale(null, now)).isFalse();
        assertThat(MarkerRules.isStale(now.minusSeconds(15 * 60), now)).isFalse();
        assertThat(MarkerRules.isStale(now.minusSeconds(15 * 60 + 1), now)).isTrue();
    }

    @Test
    void fingerprintsRawSnapshotsByContent() {
        var first = List.of(position(3, "10", "Trip 1"));
        var again = List.of(position(3, "10", "Trip 1"));
        var changed = List.of(position(3, "10", "Trip 2"));

        assertThat(MarkerRules.fingerprint(again)).isEqualTo(MarkerRules.fingerprint(first));
        assertThat(MarkerRules.fingerprint(changed)).isNotEqualTo(MarkerRules.fingerprint(first));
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

        assertThat(MarkerRules.fingerprint(List.of(there)))
                .as("a trip that moved must repaint the map")
                .isNotEqualTo(MarkerRules.fingerprint(List.of(here)));
    }

    @Test
    void anEmptySnapshotHasAStableFingerprint() {
        assertThat(MarkerRules.fingerprint(List.of())).isEqualTo(MarkerRules.fingerprint(List.of()));
    }

    private static TripPosition position(int routeType, String routeShortName, String tripShortName) {
        return new TripPosition(52.5, 13.4, null, routeShortName, routeType, null, tripShortName, null, null, null, 7);
    }
}
