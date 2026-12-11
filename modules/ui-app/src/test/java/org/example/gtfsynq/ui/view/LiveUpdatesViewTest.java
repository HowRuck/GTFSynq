package org.example.gtfsynq.ui.view;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.vaadin.flow.component.Component;
import com.vaadin.flow.component.UI;
import com.vaadin.flow.component.splitlayout.SplitLayout;
import java.util.ArrayDeque;
import java.util.NoSuchElementException;
import org.example.gtfsynq.shared.protocol.query.TripUpdate;
import org.example.gtfsynq.ui.client.GtfsQueryClient;
import org.junit.jupiter.api.Test;

/// Detail-pane behaviour of the live view: where the pane is placed and what it shows before data
/// arrives. The marker payload and its rules are covered by MarkerPresentationTest and
/// MarkerRulesTest.
class LiveUpdatesViewTest {

    @Test
    void opensTheDetailPaneInItsLoadingStateFromTheTable() {
        withView(view -> {
            view.showTrip(TripUpdate.newBuilder()
                    .setTripUpdateId(7)
                    .setFeedId("feed")
                    .setTripId("trip-id")
                    .build());

            assertTrue(child(view, "trip-detail").isVisible(), "the pane is open before the stop times arrive");
            assertTrue(child(view, "trip-detail-loading").isVisible(), "the pane shows that data is loading");
            assertFalse(child(view, "trip-detail-split").isVisible(), "the timeline waits for the stop times");
        });
    }

    @Test
    void opensTheDetailPaneInItsLoadingStateFromTheMap() {
        withView(view -> {
            view.openTripFromMap(7);

            assertTrue(child(view, "trip-detail").isVisible(), "the marker opens the pane immediately");
            assertTrue(child(view, "trip-detail-loading").isVisible(), "the pane shows that data is loading");
            assertFalse(child(view, "trip-detail-split").isVisible(), "the timeline waits for the stop times");
        });
    }

    @Test
    void opensTheDetailPaneInTheSplitOnWideViewports() {
        withView(view -> {
            view.showTrip(TripUpdate.newBuilder().setTripUpdateId(7).build());

            assertSame(child(view, "trip-detail"), overviewSplit(view).getSecondaryComponent());
            assertFalse(view.detailDialog.isOpened(), "wide viewports keep the split pane, not a dialog");
        });
    }

    @Test
    void opensTheDetailPaneAsADialogOverlayOnNarrowViewports() {
        withView(view -> {
            view.mobile = true;
            view.showTrip(TripUpdate.newBuilder().setTripUpdateId(7).build());

            assertTrue(view.detailDialog.isOpened(), "the pane opens as a modal overlay");
            assertTrue(view.detailDialog.getChildren().anyMatch(component -> component.hasClassName("trip-detail")));
            assertNull(overviewSplit(view).getSecondaryComponent(), "the map and table keep the full width");
        });
    }

    private static SplitLayout overviewSplit(LiveUpdatesView view) {
        return view.getChildren()
                .filter(SplitLayout.class::isInstance)
                .map(SplitLayout.class::cast)
                .findFirst()
                .orElseThrow();
    }

    /// The first descendant with the class, so a test can inspect a nested pane.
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

    private static void withView(java.util.function.Consumer<LiveUpdatesView> assertions) {
        UI.setCurrent(new UI());
        try {
            assertions.accept(new LiveUpdatesView(new GtfsQueryClient()));
        } finally {
            UI.setCurrent(null);
        }
    }
}
