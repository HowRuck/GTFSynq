package org.example.gtfsynq.ui.viewmodel;

import static org.assertj.core.api.Assertions.*;

import org.example.gtfsynq.ui.data.TripRow;
import org.junit.jupiter.api.Test;

/// The pane's selection and the two token streams that keep replies honest.
///
/// A stop-time load and a map-popup lookup both arrive asynchronously, and both can land after the
/// user has moved to another trip. These are the rules that decide which of them still counts.
class DetailViewModelTest {

    @Test
    void aClosedPaneShowsNoTrip() {
        assertThat(new DetailViewModel().selection().isEmpty()).isTrue();
    }

    @Test
    void openingATripReplacesThePreviousSelection() {
        var model = new DetailViewModel();

        model.show(trip(1));
        model.show(trip(2));

        assertThat(model.selection().orElseThrow().tripUpdateId()).isEqualTo(2);
    }

    @Test
    void aNewerSelectionRejectsTheOlderTimelineReply() {
        var model = new DetailViewModel();
        model.show(trip(1));
        var stale = model.beginDetail();

        model.show(trip(2));
        var current = model.beginDetail();

        assertThat(model.acceptsDetail(stale))
                .as("the trip the user left must not repaint the pane")
                .isFalse();
        assertThat(model.acceptsDetail(current)).isTrue();
    }

    @Test
    void aTableRowSupersedesALookupThatIsStillOnTheWay() {
        var model = new DetailViewModel();
        var lookup = model.beginLookup();

        // Opening from a table row takes a lookup token too, so the popup's row is dropped.
        model.beginLookup();

        assertThat(model.acceptsLookup(lookup)).isFalse();
    }

    @Test
    void closingDropsBothKindsOfReply() {
        var model = new DetailViewModel();
        model.show(trip(1));
        var lookup = model.beginLookup();
        var detail = model.beginDetail();

        model.close();

        assertThat(model.selection().isEmpty()).isTrue();
        assertThat(model.acceptsLookup(lookup))
                .as("a lookup must not reopen a closed pane")
                .isFalse();
        assertThat(model.acceptsDetail(detail)).isFalse();
    }

    @Test
    void theSameFailureIsNewsOnceAndAgainAfterATimeline() {
        var model = new DetailViewModel();
        model.show(trip(1));

        assertThat(model.reportError("VictoriaMetrics is down")).isTrue();
        assertThat(model.reportError("VictoriaMetrics is down"))
                .as("a poll must not repeat the notification")
                .isFalse();
        assertThat(model.reportError("deadline exceeded"))
                .as("a different failure is news")
                .isTrue();

        model.timelineShown();

        assertThat(model.reportError("VictoriaMetrics is down"))
                .as("after a good timeline the old failure is news again")
                .isTrue();
    }

    @Test
    void openingATripForgetsThePreviousTimeline() {
        var model = new DetailViewModel();
        model.show(trip(1));
        model.timelineShown();

        model.show(trip(2));

        assertThat(model.showsTimeline())
                .as("a new trip starts without a timeline")
                .isFalse();
    }

    private static TripRow trip(long tripUpdateId) {
        return TripRow.stub(tripUpdateId);
    }
}
