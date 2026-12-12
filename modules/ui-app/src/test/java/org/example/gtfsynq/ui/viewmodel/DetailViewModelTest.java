package org.example.gtfsynq.ui.viewmodel;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.example.gtfsynq.ui.data.TripRow;
import org.junit.jupiter.api.Test;

/// The pane's selection and the two token streams that keep replies honest.
///
/// A stop-time load and a map-popup lookup both arrive asynchronously, and both can land after the
/// user has moved to another trip. These are the rules that decide which of them still counts.
class DetailViewModelTest {

    @Test
    void aClosedPaneShowsNoTrip() {
        assertTrue(new DetailViewModel().selection().isEmpty());
    }

    @Test
    void openingATripReplacesThePreviousSelection() {
        var model = new DetailViewModel();

        model.show(trip(1));
        model.show(trip(2));

        assertEquals(2, model.selection().orElseThrow().tripUpdateId());
    }

    @Test
    void aNewerSelectionRejectsTheOlderTimelineReply() {
        var model = new DetailViewModel();
        model.show(trip(1));
        var stale = model.beginDetail();

        model.show(trip(2));
        var current = model.beginDetail();

        assertFalse(model.acceptsDetail(stale), "the trip the user left must not repaint the pane");
        assertTrue(model.acceptsDetail(current));
    }

    @Test
    void aTableRowSupersedesALookupThatIsStillOnTheWay() {
        var model = new DetailViewModel();
        var lookup = model.beginLookup();

        // Opening from a table row takes a lookup token too, so the popup's row is dropped.
        model.beginLookup();

        assertFalse(model.acceptsLookup(lookup));
    }

    @Test
    void closingDropsBothKindsOfReply() {
        var model = new DetailViewModel();
        model.show(trip(1));
        var lookup = model.beginLookup();
        var detail = model.beginDetail();

        model.close();

        assertTrue(model.selection().isEmpty());
        assertFalse(model.acceptsLookup(lookup), "a lookup must not reopen a closed pane");
        assertFalse(model.acceptsDetail(detail));
    }

    @Test
    void theSameFailureIsNewsOnceAndAgainAfterATimeline() {
        var model = new DetailViewModel();
        model.show(trip(1));

        assertTrue(model.reportError("VictoriaMetrics is down"));
        assertFalse(model.reportError("VictoriaMetrics is down"), "a poll must not repeat the notification");
        assertTrue(model.reportError("deadline exceeded"), "a different failure is news");

        model.timelineShown();

        assertTrue(model.reportError("VictoriaMetrics is down"), "after a good timeline the old failure is news again");
    }

    @Test
    void openingATripForgetsThePreviousTimeline() {
        var model = new DetailViewModel();
        model.show(trip(1));
        model.timelineShown();

        model.show(trip(2));

        assertFalse(model.showsTimeline(), "a new trip starts without a timeline");
    }

    private static TripRow trip(long tripUpdateId) {
        return TripRow.stub(tripUpdateId);
    }
}
