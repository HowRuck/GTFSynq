package org.example.gtfsynq.ui.viewmodel;

import static org.assertj.core.api.Assertions.*;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import org.example.gtfsynq.ui.data.MetricRange;
import org.example.gtfsynq.ui.data.MetricSource;
import org.example.gtfsynq.ui.data.MetricWindow;
import org.example.gtfsynq.ui.viewmodel.MetricsViewModel.PanelState;
import org.junit.jupiter.api.Test;

/// The panel rules, without a UI: a reply means series or a gap, one failing query stays on its own
/// panel, a load that is already running is not stacked, and every query of one load covers the same
/// window.
class MetricsViewModelTest {

    private static final String POINTS = "up";
    private static final String NOTHING = "empty";

    private static final Instant NOW = Instant.parse("2026-12-13T12:00:00Z");

    @Test
    void nothingIsSaidAboutAPanelBeforeTheFirstLoad() {
        var model = model(new FakeSource(true, _ -> List.of()));

        assertThat(model.panel(0).peek()).as("a panel says nothing until asked").isInstanceOf(PanelState.Idle.class);
    }

    @Test
    void aLoadFillsEachPanelWithWhatItsOwnQueryReturned() {
        var model = model(new FakeSource(true, query -> query.equals(POINTS) ? series(1, 2) : List.of()));

        model.load();

        assertThat(model.panel(0).peek())
                .as("a series with points is drawn")
                .isEqualTo(new PanelState.Loaded(series(1, 2)));
        assertThat(model.panel(1).peek())
                .as("a reply whose series are all empty is a gap, not a failure")
                .isEqualTo(new PanelState.Empty());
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

        assertThat(model.panel(1).peek())
                .as("the failure is reported on the panel whose query failed")
                .isEqualTo(new PanelState.Failed("VictoriaMetrics answered HTTP 503"));
        assertThat(model.panel(0).peek())
                .as("the other panels still show their own reply")
                .isEqualTo(new PanelState.Loaded(series(1, 2)));
    }

    @Test
    void aDisabledBackendTurnsEveryPanelOffWithoutQuerying() {
        var source = new FakeSource(false, _ -> series(1, 2));
        var model = model(source);

        model.load();

        assertThat(model.panel(0).peek()).isEqualTo(new PanelState.Disabled());
        assertThat(model.panel(1).peek()).isEqualTo(new PanelState.Disabled());
        assertThat(source.windows.size())
                .as("a backend that is not configured is not asked")
                .isEqualTo(0);
    }

    @Test
    void theFirstLoadCoversTheLastHour() {
        var source = new FakeSource(true, _ -> series(1, 2));

        model(source).load();

        assertThat(source.windows.getFirst())
                .as("every panel opens on the detail the Grafana dashboard shows")
                .isEqualTo(MetricWindow.last(Duration.ofHours(1), NOW));
    }

    @Test
    void oneLoadAsksEveryPanelForTheSameWindow() {
        var source = new FakeSource(true, _ -> series(1, 2));

        model(source).load();

        assertThat(source.windows.size()).as("one query per panel").isEqualTo(2);
        assertThat(source.windows.get(1)).as("their timestamps have to line up").isEqualTo(source.windows.get(0));
    }

    @Test
    void theRangeAUserPicksIsLoaded() {
        var source = new FakeSource(true, _ -> series(1, 2));
        var model = model(source);

        model.showRange(MetricRange.last(Duration.ofDays(7)));

        assertThat(source.windows.getLast())
                .as("a preset asks for the week up to the moment of the load")
                .isEqualTo(MetricWindow.last(Duration.ofDays(7), NOW));
        assertThat(model.panel(0).peek()).as("and the panels show it").isEqualTo(new PanelState.Loaded(series(1, 2)));
    }

    @Test
    void aLoadIsNotStackedOnOneThatIsStillRunning() {
        var executor = new QueuedExecutor();
        var source = new FakeSource(true, _ -> series(1, 2));
        var model = new MetricsViewModel(source, List.of(POINTS, NOTHING), List.of(), executor, clock());

        model.load();
        model.load();

        assertThat(executor.pending())
                .as("the second load is dropped, not queued behind the first")
                .isEqualTo(1);
        assertThat(model.panel(0).peek()).as("the panels show the load").isInstanceOf(PanelState.Loading.class);
    }

    @Test
    void aRangePickedWhileALoadRunsIsLoadedOnceThatLoadFinishes() {
        var executor = new QueuedExecutor();
        var source = new FakeSource(true, _ -> series(1, 2));
        var model = new MetricsViewModel(source, List.of(POINTS), List.of(), executor, clock());

        model.load();
        model.showRange(MetricRange.last(Duration.ofDays(30)));
        executor.runPending();

        assertThat(source.windows.size())
                .as("the range change is not lost while a query is in flight")
                .isEqualTo(2);
        assertThat(source.windows.getLast())
                .as("the charts end on the range the user picked, not the one they replaced")
                .isEqualTo(MetricWindow.last(Duration.ofDays(30), NOW));
        assertThat(model.panel(0).peek()).isInstanceOf(PanelState.Loaded.class);
    }

    @Test
    void theRepliesLandTogetherWhenTheBackgroundLoadFinishes() {
        var executor = new QueuedExecutor();
        var model = new MetricsViewModel(
                new FakeSource(true, _ -> series(1, 2)), List.of(POINTS), List.of(), executor, clock());

        model.load();
        executor.runPending();

        assertThat(model.panel(0).peek()).isEqualTo(new PanelState.Loaded(series(1, 2)));
    }

    @Test
    void aFunnelQueryCarriesTheWindowSpanAndEndsAtItsEnd() {
        var source = new FakeSource(true, _ -> series(1, 2));
        var model = new MetricsViewModel(source, List.of(POINTS), List.of("count[%s]"), Runnable::run, clock());

        model.load();

        assertThat(model.funnel(0).peek()).isEqualTo(new PanelState.Loaded(series(1, 2)));
        assertThat(source.instantQueries)
                .as("the lookback is the window's span")
                .isEqualTo(List.of("count[3600s]"));
        assertThat(source.instants)
                .as("the count is evaluated at the window's end")
                .isEqualTo(List.of(NOW));
    }

    @Test
    void aFailingFunnelQueryStaysOnItsOwnGroup() {
        var source = new FakeSource(true, query -> {
            if (query.startsWith("count")) {
                throw new IllegalStateException("VictoriaMetrics answered HTTP 503");
            }
            return series(1, 2);
        });
        var model = new MetricsViewModel(
                source, List.of(POINTS), List.of("count[%s]", "other[%s]"), Runnable::run, clock());

        model.load();

        assertThat(model.funnel(0).peek())
                .as("the failure is reported on the group whose query failed")
                .isEqualTo(new PanelState.Failed("VictoriaMetrics answered HTTP 503"));
        assertThat(model.funnel(1).peek())
                .as("the other group still shows its own reply")
                .isEqualTo(new PanelState.Loaded(series(1, 2)));
        assertThat(model.panel(0).peek())
                .as("the charts are unaffected")
                .isEqualTo(new PanelState.Loaded(series(1, 2)));
    }

    @Test
    void aDisabledBackendTurnsTheFunnelsOffWithoutQuerying() {
        var source = new FakeSource(false, _ -> series(1, 2));
        var model = new MetricsViewModel(source, List.of(POINTS), List.of("count[%s]"), Runnable::run, clock());

        model.load();

        assertThat(model.funnel(0).peek()).isEqualTo(new PanelState.Disabled());
        assertThat(source.instants.size())
                .as("a backend that is not configured is not asked")
                .isEqualTo(0);
    }

    private static MetricsViewModel model(MetricSource source) {
        return new MetricsViewModel(source, List.of(POINTS, NOTHING), List.of(), Runnable::run, clock());
    }

    private static Clock clock() {
        return Clock.fixed(NOW, ZoneOffset.UTC);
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

        private final List<MetricWindow> windows = new ArrayList<>();

        private final List<String> instantQueries = new ArrayList<>();

        private final List<Instant> instants = new ArrayList<>();

        private FakeSource(boolean enabled, Function<String, List<Series>> replies) {
            this.enabled = enabled;
            this.replies = replies;
        }

        @Override
        public boolean enabled() {
            return enabled;
        }

        @Override
        public List<Series> range(String query, MetricWindow window) {
            windows.add(window);
            return replies.apply(query);
        }

        @Override
        public List<Series> instant(String query, Instant at) {
            instantQueries.add(query);
            instants.add(at);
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
