package org.example.gtfsynq.ui.component.live;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.example.gtfsynq.ui.component.live.MarkerPresentation.MarkerTexts;
import org.example.gtfsynq.ui.data.TripPosition;
import org.junit.jupiter.api.Test;

class MarkerPresentationTest {

    /// Stands in for the translated bundle: GTFS type 3 is a bus, and the delay pattern carries the
    /// formatted delay in a sentence.
    private static final MarkerTexts TEXTS = new MarkerTexts(Map.of(3, "Bus"), "delayed {0}s");

    @Test
    void prefixesTheRouteWithItsTranslatedType() {
        var marker = MarkerPresentation.marker(position(3, "10", "Trip 1"), TEXTS).orElseThrow();

        assertEquals("Bus 10 \u00b7 Trip 1", marker.label());
    }

    @Test
    void fallsBackToTheNumericCodeForExtendedRouteTypes() {
        var marker =
                MarkerPresentation.marker(position(100, "10", "Trip 1"), TEXTS).orElseThrow();

        assertEquals("100 10 \u00b7 Trip 1", marker.label());
    }

    @Test
    void fallsBackToRouteAndTripIdsWithoutShortNames() {
        var trip = new TripPosition(52.5, 13.4, "route-id", null, null, "trip-id", null, null, null, null, 7);

        assertEquals(
                "route-id \u00b7 trip-id",
                MarkerPresentation.marker(trip, TEXTS).orElseThrow().label());
    }

    @Test
    void showsTheStopAndDelayInThePopup() {
        var reachedAt = Instant.now().minusSeconds(5 * 60 + 10);
        var trip = new TripPosition(
                52.5, 13.4, null, "10", 3, null, "Trip 1", "Central Station", 120, reachedAt, 7);

        var marker = MarkerPresentation.marker(trip, TEXTS).orElseThrow();

        assertEquals("Central Station \u00b7 delayed +120s", marker.detail());
        assertEquals(120, marker.delaySeconds());
        assertEquals(5, marker.reachedMinutesAgo());
    }

    @Test
    void keepsAPatternWithoutAPlaceholderAsIs() {
        // The no-provider fallback ("!live.map.delay!") carries no placeholder and must pass through.
        var texts = new MarkerTexts(Map.of(3, "Bus"), "!live.map.delay!");
        var trip = new TripPosition(
                52.5, 13.4, null, "10", 3, null, "Trip 1", "Central Station", 120, null, 7);

        assertEquals(
                "Central Station \u00b7 !live.map.delay!",
                MarkerPresentation.marker(trip, texts).orElseThrow().detail());
    }

    @Test
    void anOnTimeTripSaysZeroInsteadOfASign() {
        var trip = new TripPosition(52.5, 13.4, null, "10", 3, null, "Trip 1", null, 0, null, 7);

        var marker = MarkerPresentation.marker(trip, TEXTS).orElseThrow();

        assertEquals("delayed 0s", marker.detail(), "a feed that reports no delay is not early");
        assertEquals(0, marker.delaySeconds(), "the marker colour needs the delay itself");
    }

    @Test
    void dropsTripsWithoutFiniteCoordinates() {
        var trip = new TripPosition(
                Double.NaN, 13.4, null, "10", 3, null, "Trip 1", null, null, null, 7);

        assertTrue(MarkerPresentation.marker(trip, TEXTS).isEmpty());
    }

    @Test
    void keepsASingleTripAtTheStopCoordinate() {
        var markers = MarkerPresentation.markers(List.of(position(3, "10", "Trip 1")), TEXTS);

        assertEquals(1, markers.size());
        assertEquals(52.5, markers.getFirst().lat());
        assertEquals(13.4, markers.getFirst().lon());
        assertEquals(7, markers.getFirst().tripUpdateId());
        assertEquals(3, markers.getFirst().routeType(), "the map uses the route type to pick the mode icon");
    }

    @Test
    void leavesTheMarkerRouteTypeEmptyWhenTheFeedPublishesNone() {
        var trip = new TripPosition(52.5, 13.4, null, null, null, null, null, null, null, null, 7);

        assertNull(MarkerPresentation.marker(trip, TEXTS).orElseThrow().routeType());
    }

    @Test
    void spreadsTripsThatShareOneStopCoordinate() {
        var first = position(3, "10", "Trip 1");
        var second = position(3, "10", "Trip 2");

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

    private static TripPosition position(int routeType, String routeShortName, String tripShortName) {
        return new TripPosition(
                52.5, 13.4, null, routeShortName, routeType, null, tripShortName, null, null, null, 7);
    }
}
