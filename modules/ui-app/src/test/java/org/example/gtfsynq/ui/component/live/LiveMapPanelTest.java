package org.example.gtfsynq.ui.component.live;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.vaadin.flow.component.card.Card;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import org.example.gtfsynq.ui.data.MarkerSnapshot;
import org.example.gtfsynq.ui.data.MarkerSource;
import org.example.gtfsynq.ui.data.TripPosition;
import org.example.gtfsynq.ui.support.TestUi;
import org.junit.jupiter.api.Test;

/// The panel owns the map together with the lock that covers it, and loads through `MarkerSource`
/// rather than the client, so a test renders it against a fixed snapshot. The shared executor is
/// replaced by one that runs the task on the calling thread, which makes every refresh finish
/// before it returns and the assertions deterministic.
class LiveMapPanelTest {

    @Test
    void coversTheMapWhileNoSnapshotHasLoaded() {
        withPanel(TestMarkerSource.failing(), panel -> {
            assertTrue(panel.lockOverlay().isVisible(), "the overlay covers a map with no markers on it");
            assertTrue(interactionBlocked(panel), "nothing behind the blur can be clicked or focused");
            assertEquals(
                    panel.getTranslation("live.map.unavailable.title"),
                    lockCard(panel).getTitleAsText(),
                    "the card says why the map cannot be used");
        });
    }

    @Test
    void unlocksTheMapOnceASnapshotIsShown() {
        withPanel(TestMarkerSource.replying(snapshot()), panel -> {
            panel.refresh(true);

            assertFalse(panel.lockOverlay().isVisible(), "markers of a fresh snapshot unlock the map");
            assertFalse(interactionBlocked(panel), "a marker can be opened again");
            assertTrue(markers(panel).startsWith("[["), "the payload reached the map element");
            assertTrue(
                    markers(panel).contains("\"42\""),
                    "the trip update id travels as a string, so a large id is not rounded");
        });
    }

    @Test
    void keepsTheMapLockedWhenTheFirstLoadFails() {
        withPanel(TestMarkerSource.failing(), panel -> {
            panel.refresh(true);

            assertTrue(panel.lockOverlay().isVisible(), "a failed first load leaves nothing to show");
            assertTrue(interactionBlocked(panel));
            assertNull(panel.map().getElement().getProperty("markers"), "nothing was pushed to the map");
        });
    }

    @Test
    void doesNotPushAnUnchangedSnapshotAgain() {
        withPanel(TestMarkerSource.replying(snapshot()), panel -> {
            panel.refresh(true);
            var pushes = new AtomicInteger();
            panel.map().getElement().addPropertyChangeListener("markers", event -> pushes.incrementAndGet());

            panel.refresh(false);

            assertEquals(0, pushes.get(), "an identical snapshot skips the payload build and the push");
        });
    }

    @Test
    void showsAPushedSnapshotWithoutQueryingTheSource() {
        var source = TestMarkerSource.replying(snapshot());
        withPanel(source, panel -> {
            panel.show(snapshot());

            assertTrue(markers(panel).startsWith("[["), "the streamed snapshot reaches the map element");
            assertEquals(0, source.calls(), "a pushed snapshot does not trigger another backend query");
        });
    }

    /// A panel attached to a UI that is current and holds its session lock, as in a request: a signal
    /// write only reaches an attached component under those conditions.
    private static void withPanel(MarkerSource source, Consumer<LiveMapPanel> assertions) {
        try (var ui = new TestUi()) {
            var panel = new LiveMapPanel(source, tripUpdateId -> {}, () -> {}, Runnable::run);
            assertions.accept(ui.show(panel));
        }
    }

    /// One trip two minutes old, which is well inside the age at which markers stop being trusted.
    private static MarkerSnapshot snapshot() {
        var now = Instant.now();
        var position = new TripPosition(
                52.5,
                13.4,
                "route-10",
                "10",
                3,
                "trip-1",
                "Trip 1",
                "Central",
                120,
                now.minus(Duration.ofMinutes(2)),
                42);
        return new MarkerSnapshot(List.of(position), now);
    }

    /// Whether the panel took the map out of pointer and keyboard interaction, which the element
    /// attribute does by presence.
    private static boolean interactionBlocked(LiveMapPanel panel) {
        return panel.map().getElement().getAttribute("inert") != null;
    }

    private static String markers(LiveMapPanel panel) {
        return panel.map().getElement().getProperty("markers", "");
    }

    private static Card lockCard(LiveMapPanel panel) {
        return (Card) panel.lockOverlay().getComponentAt(0);
    }
}
