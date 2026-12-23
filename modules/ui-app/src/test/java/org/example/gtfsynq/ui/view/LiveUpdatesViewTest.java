package org.example.gtfsynq.ui.view;

import static org.assertj.core.api.Assertions.*;

import com.vaadin.flow.component.Component;
import com.vaadin.flow.component.UI;
import com.vaadin.flow.component.splitlayout.SplitLayout;
import java.util.ArrayDeque;
import java.util.NoSuchElementException;
import org.example.gtfsynq.ui.client.GtfsQueryClient;
import org.example.gtfsynq.ui.data.TripRow;
import org.junit.jupiter.api.Test;

/// Detail-pane behaviour of the live view: where the pane is placed and what it shows before data
/// arrives. The marker payload and its rules are covered by MarkerPresentationTest and
/// MarkerRulesTest.
class LiveUpdatesViewTest {

    @Test
    void opensTheDetailPaneInItsLoadingStateFromTheTable() {
        withView(view -> {
            view.showTrip(TripRow.stub(7));

            assertThat(child(view, "trip-detail").isVisible())
                    .as("the pane is open before the stop times arrive")
                    .isTrue();
            assertThat(child(view, "trip-detail-loading").isVisible())
                    .as("the pane shows that data is loading")
                    .isTrue();
            assertThat(child(view, "trip-detail-split").isVisible())
                    .as("the timeline waits for the stop times")
                    .isFalse();
        });
    }

    @Test
    void opensTheDetailPaneInItsLoadingStateFromTheMap() {
        withView(view -> {
            view.openTripFromMap(7);

            assertThat(child(view, "trip-detail").isVisible())
                    .as("the marker opens the pane immediately")
                    .isTrue();
            assertThat(child(view, "trip-detail-loading").isVisible())
                    .as("the pane shows that data is loading")
                    .isTrue();
            assertThat(child(view, "trip-detail-split").isVisible())
                    .as("the timeline waits for the stop times")
                    .isFalse();
        });
    }

    @Test
    void opensTheDetailPaneInTheSplitOnWideViewports() {
        withView(view -> {
            view.showTrip(TripRow.stub(7));

            assertThat(overviewSplit(view).getSecondaryComponent()).isSameAs(child(view, "trip-detail"));
            assertThat(view.detailDialog.isOpened())
                    .as("wide viewports keep the split pane, not a dialog")
                    .isFalse();
        });
    }

    @Test
    void opensTheDetailPaneAsADialogOverlayOnNarrowViewports() {
        withView(view -> {
            view.mobile = true;
            view.showTrip(TripRow.stub(7));

            assertThat(view.detailDialog.isOpened())
                    .as("the pane opens as a modal overlay")
                    .isTrue();
            assertThat(view.detailDialog.getChildren().anyMatch(component -> component.hasClassName("trip-detail")))
                    .isTrue();
            assertThat(overviewSplit(view).getSecondaryComponent())
                    .as("the map and table keep the full width")
                    .isNull();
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
