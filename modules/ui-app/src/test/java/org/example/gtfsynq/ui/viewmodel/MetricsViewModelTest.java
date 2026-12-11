package org.example.gtfsynq.ui.viewmodel;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import org.example.gtfsynq.ui.data.MetricSource;
import org.example.gtfsynq.ui.viewmodel.MetricsViewModel.PanelState;
import org.junit.jupiter.api.Test;

/// The panel rules, without a UI: a reply means series or a gap, one failing query stays on its own
/// panel, and a load that is already running is not stacked.
class MetricsViewModelTest {

    private static final String POINTS = "up";
    private static final String NOTHING = "empty";

    @Test
    void nothingIsSaidAboutAPanelBeforeTheFirstLoad() {
        var model = model(new FakeSource(true, _ -> List.of()));

        assertInstanceOf(PanelState.Idle.class, model.panel(0).peek(), "a panel says nothing until asked");
    }

    @Test
    void aLoadFillsEachPanelWithWhatItsOwnQueryReturned() {
        var model = model(new FakeSource(true, query -> query.equals(POINTS) ? series(1, 2) : List.of()));

        model.load();

        assertEquals(new PanelState.Loaded(series(1, 2)), model.panel(0).peek(), "a series with points is drawn");
        assertEquals(
                new PanelState.Empty(),
                model.panel(1).peek(),
                "a reply whose series are all empty is a gap, not a failure");
    }

    @Test
    void aFailingQueryStaysOnItsOwnPanel() {
        var model = model(new FakeSource(true, query -> {
            if (query.equals(NOTHING)) {
                throw new IllegalStateException("VictoriaMetrics answered HTTP 503");
            }
            return series(1, 2);
        }));

        model.load();

        assertEquals(
                new PanelState.Failed("VictoriaMetrics answered HTTP 503"),
                model.panel(1).peek(),
                "the failure is reported on the panel whose query failed");
        assertEquals(
                new PanelState.Loaded(series(1, 2)),
                model.panel(0).peek(),
                "the other panels still show their own reply");
    }

    @Test
    void aDisabledBackendTurnsEveryPanelOffWithoutQuerying() {
        var source = new FakeSource(false, _ -> series(1, 2));
        var model = model(source);

        model.load();

        assertEquals(new PanelState.Disabled(), model.panel(0).peek());
        assertEquals(new PanelState.Disabled(), model.panel(1).peek());
        assertEquals(0, source.queries, "a backend that is not configured is not asked");
    }

    @Test
    void aLoadIsNotStackedOnOneThatIsStillRunning() {
        var executor = new QueuedExecutor();
        var source = new FakeSource(true, _ -> series(1, 2));
        var model = new MetricsViewModel(source, List.of(POINTS, NOTHING), executor);

        model.load();
        model.load();

        assertEquals(1, executor.pending(), "the second load is dropped, not queued behind the first");
        assertInstanceOf(PanelState.Loading.class, model.panel(0).peek(), "the panels show the load");
    }

    @Test
    void theRepliesLandTogetherWhenTheBackgroundLoadFinishes() {
        var executor = new QueuedExecutor();
        var model = new MetricsViewModel(new FakeSource(true, _ -> series(1, 2)), List.of(POINTS), executor);

        model.load();
        executor.runPending();

        assertEquals(new PanelState.Loaded(series(1, 2)), model.panel(0).peek());
    }

    private static MetricsViewModel model(MetricSource source) {
        return new MetricsViewModel(source, List.of(POINTS, NOTHING), Runnable::run);
    }

    private static List<MetricSource.Series> series(double... values) {
        var points = new ArrayList<MetricSource.Point>();
        for (var index = 0; index < values.length; index++) {
            points.add(new MetricSource.Point(Instant.EPOCH.plusSeconds(60L * index), values[index]));
        }
        return List.of(new MetricSource.Series(Map.of("outcome", "ok"), List.copyOf(points)));
    }

    /// A metrics backend whose answers, or failures, each query decides for itself.
    private static final class FakeSource implements MetricSource {

        private final boolean enabled;
        private final Function<String, List<Series>> replies;
        private int queries;

        private FakeSource(boolean enabled, Function<String, List<Series>> replies) {
            this.enabled = enabled;
            this.replies = replies;
        }

        @Override
        public boolean enabled() {
            return enabled;
        }

        @Override
        public List<Series> range(String query, Duration lookback, Duration step) {
            queries++;
            return replies.apply(query);
        }
    }

    /// Holds the queued work, so a test decides when the background load runs.
    private static final class QueuedExecutor implements java.util.concurrent.Executor {

        private final Deque<Runnable> queue = new ArrayDeque<>();

        @Override
        public void execute(Runnable command) {
            queue.add(command);
        }

        private int pending() {
            return queue.size();
        }

        private void runPending() {
            while (!queue.isEmpty()) {
                queue.remove().run();
            }
        }
    }
}
