package org.example.gtfsynq.ui.component.live;

import static org.assertj.core.api.Assertions.*;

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
            assertThat(panel.lockOverlay().isVisible())
                    .as("the overlay covers a map with no markers on it")
                    .isTrue();
            assertThat(interactionBlocked(panel))
                    .as("nothing behind the blur can be clicked or focused")
                    .isTrue();
            assertThat(lockCard(panel).getTitleAsText())
                    .as("the card says why the map cannot be used")
                    .isEqualTo(panel.getTranslation("live.map.unavailable.title"));
        });
    }

    @Test
    void unlocksTheMapOnceASnapshotIsShown() {
        withPanel(TestMarkerSource.replying(snapshot()), panel -> {
            panel.refresh(true);

            assertThat(panel.lockOverlay().isVisible())
                    .as("markers of a fresh snapshot unlock the map")
                    .isFalse();
            assertThat(interactionBlocked(panel))
                    .as("a marker can be opened again")
                    .isFalse();
            assertThat(markers(panel).startsWith("[["))
                    .as("the payload reached the map element")
                    .isTrue();
            assertThat(markers(panel).contains("\"42\""))
                    .as("the trip update id travels as a string, so a large id is not rounded")
                    .isTrue();
        });
    }

    @Test
    void keepsTheMapLockedWhenTheFirstLoadFails() {
        withPanel(TestMarkerSource.failing(), panel -> {
            panel.refresh(true);

            assertThat(panel.lockOverlay().isVisible())
                    .as("a failed first load leaves nothing to show")
                    .isTrue();
            assertThat(interactionBlocked(panel)).isTrue();
            assertThat(panel.map().getElement().getProperty("markers"))
                    .as("nothing was pushed to the map")
                    .isNull();
        });
    }

    @Test
    void doesNotPushAnUnchangedSnapshotAgain() {
        withPanel(TestMarkerSource.replying(snapshot()), panel -> {
            panel.refresh(true);
            var pushes = new AtomicInteger();
            panel.map().getElement().addPropertyChangeListener("markers", event -> pushes.incrementAndGet());

            panel.refresh(false);

            assertThat(pushes.get())
                    .as("an identical snapshot skips the payload build and the push")
                    .isEqualTo(0);
        });
    }

    @Test
    void showsAPushedSnapshotWithoutQueryingTheSource() {
        var source = TestMarkerSource.replying(snapshot());
        withPanel(source, panel -> {
            panel.show(snapshot());

            assertThat(markers(panel).startsWith("[["))
                    .as("the streamed snapshot reaches the map element")
                    .isTrue();
            assertThat(source.calls())
                    .as("a pushed snapshot does not trigger another backend query")
                    .isEqualTo(0);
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
