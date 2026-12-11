package org.example.gtfsynq.ui.component.live;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.protobuf.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.example.gtfsynq.shared.protocol.query.TripMarker;
import org.example.gtfsynq.ui.component.live.MarkerPresentation.MarkerTexts;
import org.junit.jupiter.api.Test;

class MarkerPresentationTest {

    /// Stands in for the translated bundle: GTFS type 3 is a bus, and the delay pattern carries the
    /// formatted delay in a sentence.
    private static final MarkerTexts TEXTS = new MarkerTexts(Map.of(3, "Bus"), "delayed {0}s");

    @Test
    void prefixesTheRouteWithItsTranslatedType() {
        var marker = MarkerPresentation.marker(marker(3, "10", "Trip 1"), TEXTS).orElseThrow();

        assertEquals("Bus 10 \u00b7 Trip 1", marker.label());
    }

    @Test
    void fallsBackToTheNumericCodeForExtendedRouteTypes() {
        var marker =
                MarkerPresentation.marker(marker(100, "10", "Trip 1"), TEXTS).orElseThrow();

        assertEquals("100 10 \u00b7 Trip 1", marker.label());
    }

    @Test
    void fallsBackToRouteAndTripIdsWithoutShortNames() {
        var update = TripMarker.newBuilder()
                .setLat(52.5)
                .setLon(13.4)
                .setRouteId("route-id")
                .setTripId("trip-id")
                .build();

        assertEquals(
                "route-id \u00b7 trip-id",
                MarkerPresentation.marker(update, TEXTS).orElseThrow().label());
    }

    @Test
    void showsTheStopAndDelayInThePopup() {
        var reachedAt = Instant.now().minusSeconds(5 * 60 + 10);
        var update = marker(3, "10", "Trip 1").toBuilder()
                .setStopName("Central Station")
                .setDelaySeconds(120)
                .setReachedAt(Timestamp.newBuilder().setSeconds(reachedAt.getEpochSecond()))
                .build();

        var marker = MarkerPresentation.marker(update, TEXTS).orElseThrow();

        assertEquals("Central Station \u00b7 delayed +120s", marker.detail());
        assertEquals(120, marker.delaySeconds());
        assertEquals(5, marker.reachedMinutesAgo());
    }

    @Test
    void keepsAPatternWithoutAPlaceholderAsIs() {
        // The no-provider fallback ("!live.map.delay!") carries no placeholder and must pass through.
        var texts = new MarkerTexts(Map.of(3, "Bus"), "!live.map.delay!");
        var update = marker(3, "10", "Trip 1").toBuilder()
                .setDelaySeconds(120)
                .setStopName("Central Station")
                .build();

        assertEquals(
                "Central Station \u00b7 !live.map.delay!",
                MarkerPresentation.marker(update, texts).orElseThrow().detail());
    }

    @Test
    void dropsTripsWithoutFiniteCoordinates() {
        var update = marker(3, "10", "Trip 1").toBuilder().setLat(Double.NaN).build();

        assertTrue(MarkerPresentation.marker(update, TEXTS).isEmpty());
    }

    @Test
    void keepsASingleTripAtTheStopCoordinate() {
        var markers = MarkerPresentation.markers(List.of(marker(3, "10", "Trip 1")), TEXTS);

        assertEquals(1, markers.size());
        assertEquals(52.5, markers.getFirst().lat());
        assertEquals(13.4, markers.getFirst().lon());
        assertEquals(7, markers.getFirst().tripUpdateId());
        assertEquals(3, markers.getFirst().routeType(), "the map uses the route type to pick the mode icon");
    }

    @Test
    void leavesTheMarkerRouteTypeEmptyWhenTheFeedPublishesNone() {
        var update = TripMarker.newBuilder()
                .setLat(52.5)
                .setLon(13.4)
                .setTripUpdateId(7)
                .build();

        assertNull(MarkerPresentation.marker(update, TEXTS).orElseThrow().routeType());
    }

    @Test
    void spreadsTripsThatShareOneStopCoordinate() {
        var first = marker(3, "10", "Trip 1");
        var second = marker(3, "10", "Trip 2");

        var markers = MarkerPresentation.markers(List.of(first, second), TEXTS);

        assertEquals(2, markers.size());
        assertTrue(
                Math.abs(markers.get(0).lat() - markers.get(1).lat()) > 0
                        || Math.abs(markers.get(0).lon() - markers.get(1).lon()) > 0,
                "co-located markers must not collapse into one visible dot");
        for (var marker : markers) {
            // The spread is a few metres, well below the ~0.1 m coordinate rounding limit.
            assertTrue(Math.abs(marker.lat() - 52.5) < 0.001);
            assertTrue(Math.abs(marker.lon() - 13.4) < 0.001);
        }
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
