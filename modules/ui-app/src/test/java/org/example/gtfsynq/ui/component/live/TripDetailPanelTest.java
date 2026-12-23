package org.example.gtfsynq.ui.component.live;

import static org.assertj.core.api.Assertions.*;

import com.vaadin.flow.component.Component;
import com.vaadin.flow.component.UI;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.List;
import java.util.NoSuchElementException;
import org.example.gtfsynq.ui.data.StopRow;
import org.example.gtfsynq.ui.data.StopRow.StopEvent;
import org.example.gtfsynq.ui.data.TripRow;
import org.junit.jupiter.api.Test;

class TripDetailPanelTest {

    private static final Instant NOW = Instant.parse("2026-10-30T10:10:00Z");

    @Test
    void marksTheMostAdvancedStopThatIsNotInTheFutureAsCurrent() {
        var stops =
                List.of(stopAt("2026-10-30T10:05:00Z"), stopAt("2026-10-30T10:08:00Z"), stopAt("2026-10-30T10:12:00Z"));

        assertThat(TripDetailPanel.currentIndex(stops, NOW)).isEqualTo(1);
    }

    @Test
    void hasNoCurrentStopBeforeTheTripStarts() {
        var stops = List.of(stopAt("2026-10-30T10:12:00Z"), stopAt("2026-10-30T10:15:00Z"));

        assertThat(TripDetailPanel.currentIndex(stops, NOW)).isEqualTo(-1);
    }

    private static StopRow stopAt(String instant) {
        var arrival = new StopEvent(Instant.parse(instant), null, null);
        return new StopRow(1, "A", null, null, arrival, new StopEvent(null, null, null), true, false, null, null);
    }

    @Test
    void showsTheLoadingStateUntilTheTripArrives() {
        UI.setCurrent(new UI());
        try {
            var panel = new TripDetailPanel();
            var trip = TripRow.stub(1);

            panel.showLoading(trip);

            assertThat(child(panel, "trip-detail-loading").isVisible())
                    .as("the loading indicator fills the pane")
                    .isTrue();
            assertThat(child(panel, "trip-detail-split").isVisible())
                    .as("the map/timeline split waits for the data")
                    .isFalse();
            assertThat(child(panel, "trip-detail-timeline").isVisible())
                    .as("the timeline waits for the stop times")
                    .isFalse();

            panel.showTrip(trip, List.of(), NOW);

            assertThat(child(panel, "trip-detail-loading").isVisible()).isFalse();
            assertThat(child(panel, "trip-detail-split").isVisible())
                    .as("the map and the timeline share the pane")
                    .isTrue();
            assertThat(child(panel, "trip-detail-empty").isVisible())
                    .as("a trip without stops says so")
                    .isTrue();
            assertThat(child(panel, "trip-detail-timeline").isVisible())
                    .as("there is nothing to scroll")
                    .isFalse();
        } finally {
            UI.setCurrent(null);
        }
    }

    @Test
    void rendersOneTimelineRowPerStop() {
        UI.setCurrent(new UI());
        try {
            var panel = new TripDetailPanel();
            var trip = TripRow.stub(1);
            var stops = List.of(
                    stopAt("2026-10-30T10:05:00Z"), stopAt("2026-10-30T10:08:00Z"), stopAt("2026-10-30T10:12:00Z"));

            panel.showTrip(trip, stops, NOW);

            assertThat(panel.timelineStopCount())
                    .as("every stop keeps its own row")
                    .isEqualTo(3);
            assertThat(child(panel, "trip-detail-timeline").isVisible()).isTrue();
            assertThat(child(panel, "trip-detail-empty").isVisible())
                    .as("no empty message beside real rows")
                    .isFalse();
        } finally {
            UI.setCurrent(null);
        }
    }

    @Test
    void showsTheEmptyMessageInsteadOfTheListWhenTheTripHasNoStops() {
        UI.setCurrent(new UI());
        try {
            var panel = new TripDetailPanel();
            var trip = TripRow.stub(1);

            panel.showTrip(trip, List.of(), NOW);

            assertThat(panel.timelineStopCount()).isEqualTo(0);
            assertThat(child(panel, "trip-detail-timeline").isVisible()).isFalse();
            assertThat(child(panel, "trip-detail-empty").isVisible()).isTrue();
        } finally {
            UI.setCurrent(null);
        }
    }

    /// The first descendant with the class: the split now nests the timeline below the map.
    private static Component child(Component root, String className) {
        var pending = new ArrayDeque<Component>();
        pending.add(root);
        while (!pending.isEmpty()) {
            var current = pending.remove();
            if (current.hasClassName(className)) {
                return current;
            }
            current.getChildren().forEach(pending::add);
        }
        throw new NoSuchElementException(className);
    }
}
