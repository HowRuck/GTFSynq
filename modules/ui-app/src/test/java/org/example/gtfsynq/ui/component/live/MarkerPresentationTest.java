package org.example.gtfsynq.ui.component.live;

import static org.assertj.core.api.Assertions.*;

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
        var marker =
                MarkerPresentation.marker(position(3, "10", "Trip 1"), TEXTS).orElseThrow();

        assertThat(marker.label()).isEqualTo("Bus 10 \u00b7 Trip 1");
    }

    @Test
    void fallsBackToTheNumericCodeForExtendedRouteTypes() {
        var marker =
                MarkerPresentation.marker(position(100, "10", "Trip 1"), TEXTS).orElseThrow();

        assertThat(marker.label()).isEqualTo("100 10 \u00b7 Trip 1");
    }

    @Test
    void fallsBackToRouteAndTripIdsWithoutShortNames() {
        var trip = new TripPosition(52.5, 13.4, "route-id", null, null, "trip-id", null, null, null, null, 7);

        assertThat(MarkerPresentation.marker(trip, TEXTS).orElseThrow().label()).isEqualTo("route-id \u00b7 trip-id");
    }

    @Test
    void showsTheStopAndDelayInThePopup() {
        var reachedAt = Instant.now().minusSeconds(5 * 60 + 10);
        var trip = new TripPosition(52.5, 13.4, null, "10", 3, null, "Trip 1", "Central Station", 120, reachedAt, 7);

        var marker = MarkerPresentation.marker(trip, TEXTS).orElseThrow();

        assertThat(marker.detail()).isEqualTo("Central Station \u00b7 delayed +120s");
        assertThat(marker.delaySeconds()).isEqualTo(120);
        assertThat(marker.reachedMinutesAgo()).isEqualTo(5);
    }

    @Test
    void keepsAPatternWithoutAPlaceholderAsIs() {
        // The no-provider fallback ("!live.map.delay!") carries no placeholder and must pass through.
        var texts = new MarkerTexts(Map.of(3, "Bus"), "!live.map.delay!");
        var trip = new TripPosition(52.5, 13.4, null, "10", 3, null, "Trip 1", "Central Station", 120, null, 7);

        assertThat(MarkerPresentation.marker(trip, texts).orElseThrow().detail())
                .isEqualTo("Central Station \u00b7 !live.map.delay!");
    }

    @Test
    void anOnTimeTripSaysZeroInsteadOfASign() {
        var trip = new TripPosition(52.5, 13.4, null, "10", 3, null, "Trip 1", null, 0, null, 7);

        var marker = MarkerPresentation.marker(trip, TEXTS).orElseThrow();

        assertThat(marker.detail())
                .as("a feed that reports no delay is not early")
                .isEqualTo("delayed 0s");
        assertThat(marker.delaySeconds())
                .as("the marker colour needs the delay itself")
                .isEqualTo(0);
    }

    @Test
    void dropsTripsWithoutFiniteCoordinates() {
        var trip = new TripPosition(Double.NaN, 13.4, null, "10", 3, null, "Trip 1", null, null, null, 7);

        assertThat(MarkerPresentation.marker(trip, TEXTS).isEmpty()).isTrue();
    }

    @Test
    void keepsASingleTripAtTheStopCoordinate() {
        var markers = MarkerPresentation.markers(List.of(position(3, "10", "Trip 1")), TEXTS);

        assertThat(markers.size()).isEqualTo(1);
        assertThat(markers.getFirst().lat()).isEqualTo(52.5);
        assertThat(markers.getFirst().lon()).isEqualTo(13.4);
        assertThat(markers.getFirst().tripUpdateId()).isEqualTo(7);
        assertThat(markers.getFirst().routeType())
                .as("the map uses the route type to pick the mode icon")
                .isEqualTo(3);
    }

    @Test
    void leavesTheMarkerRouteTypeEmptyWhenTheFeedPublishesNone() {
        var trip = new TripPosition(52.5, 13.4, null, null, null, null, null, null, null, null, 7);

        assertThat(MarkerPresentation.marker(trip, TEXTS).orElseThrow().routeType())
                .isNull();
    }

    @Test
    void spreadsTripsThatShareOneStopCoordinate() {
        var first = position(3, "10", "Trip 1");
        var second = position(3, "10", "Trip 2");

        var markers = MarkerPresentation.markers(List.of(first, second), TEXTS);

        assertThat(markers.size()).isEqualTo(2);
        assertThat(Math.abs(markers.get(0).lat() - markers.get(1).lat()) > 0
                        || Math.abs(markers.get(0).lon() - markers.get(1).lon()) > 0)
                .as("co-located markers must not collapse into one visible dot")
                .isTrue();
        for (var marker : markers) {
            // The spread is a few metres, well below the ~0.1 m coordinate rounding limit.
            assertThat(Math.abs(marker.lat() - 52.5) < 0.001).isTrue();
            assertThat(Math.abs(marker.lon() - 13.4) < 0.001).isTrue();
        }
    }

    private static TripPosition position(int routeType, String routeShortName, String tripShortName) {
        return new TripPosition(52.5, 13.4, null, routeShortName, routeType, null, tripShortName, null, null, null, 7);
    }
}
