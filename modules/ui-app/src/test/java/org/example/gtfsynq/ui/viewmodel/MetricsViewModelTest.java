package org.example.gtfsynq.ui.viewmodel;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;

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
        assertEquals(0, source.windows.size(), "a backend that is not configured is not asked");
    }

    @Test
    void theFirstLoadCoversTheLastHour() {
        var source = new FakeSource(true, _ -> series(1, 2));

        model(source).load();

        assertEquals(
                MetricWindow.last(Duration.ofHours(1), NOW),
                source.windows.getFirst(),
                "every panel opens on the detail the Grafana dashboard shows");
    }

    @Test
    void oneLoadAsksEveryPanelForTheSameWindow() {
        var source = new FakeSource(true, _ -> series(1, 2));

        model(source).load();

        assertEquals(2, source.windows.size(), "one query per panel");
        assertEquals(source.windows.get(0), source.windows.get(1), "their timestamps have to line up");
    }

    @Test
    void theRangeAUserPicksIsLoaded() {
        var source = new FakeSource(true, _ -> series(1, 2));
        var model = model(source);

        model.showRange(MetricRange.last(Duration.ofDays(7)));

        assertEquals(
                MetricWindow.last(Duration.ofDays(7), NOW),
                source.windows.getLast(),
                "a preset asks for the week up to the moment of the load");
        assertEquals(new PanelState.Loaded(series(1, 2)), model.panel(0).peek(), "and the panels show it");
    }

    @Test
    void aLoadIsNotStackedOnOneThatIsStillRunning() {
        var executor = new QueuedExecutor();
        var source = new FakeSource(true, _ -> series(1, 2));
        var model = new MetricsViewModel(source, List.of(POINTS, NOTHING), List.of(), executor, clock());

        model.load();
        model.load();

        assertEquals(1, executor.pending(), "the second load is dropped, not queued behind the first");
        assertInstanceOf(PanelState.Loading.class, model.panel(0).peek(), "the panels show the load");
    }

    @Test
    void aRangePickedWhileALoadRunsIsLoadedOnceThatLoadFinishes() {
        var executor = new QueuedExecutor();
        var source = new FakeSource(true, _ -> series(1, 2));
        var model = new MetricsViewModel(source, List.of(POINTS), List.of(), executor, clock());

        model.load();
        model.showRange(MetricRange.last(Duration.ofDays(30)));
        executor.runPending();

        assertEquals(2, source.windows.size(), "the range change is not lost while a query is in flight");
        assertEquals(
                MetricWindow.last(Duration.ofDays(30), NOW),
                source.windows.getLast(),
                "the charts end on the range the user picked, not the one they replaced");
        assertInstanceOf(PanelState.Loaded.class, model.panel(0).peek());
    }

    @Test
    void theRepliesLandTogetherWhenTheBackgroundLoadFinishes() {
        var executor = new QueuedExecutor();
        var model = new MetricsViewModel(
                new FakeSource(true, _ -> series(1, 2)), List.of(POINTS), List.of(), executor, clock());

        model.load();
        executor.runPending();

        assertEquals(new PanelState.Loaded(series(1, 2)), model.panel(0).peek());
    }

    @Test
    void aFunnelQueryCarriesTheWindowSpanAndEndsAtItsEnd() {
        var source = new FakeSource(true, _ -> series(1, 2));
        var model = new MetricsViewModel(source, List.of(POINTS), List.of("count[%s]"), Runnable::run, clock());

        model.load();

        assertEquals(new PanelState.Loaded(series(1, 2)), model.funnel(0).peek());
        assertEquals(List.of("count[3600s]"), source.instantQueries, "the lookback is the window's span");
        assertEquals(List.of(NOW), source.instants, "the count is evaluated at the window's end");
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

        assertEquals(
                new PanelState.Failed("VictoriaMetrics answered HTTP 503"),
                model.funnel(0).peek(),
                "the failure is reported on the group whose query failed");
        assertEquals(
                new PanelState.Loaded(series(1, 2)),
                model.funnel(1).peek(),
                "the other group still shows its own reply");
        assertEquals(new PanelState.Loaded(series(1, 2)), model.panel(0).peek(), "the charts are unaffected");
    }

    @Test
    void aDisabledBackendTurnsTheFunnelsOffWithoutQuerying() {
        var source = new FakeSource(false, _ -> series(1, 2));
        var model = new MetricsViewModel(source, List.of(POINTS), List.of("count[%s]"), Runnable::run, clock());

        model.load();

        assertEquals(new PanelState.Disabled(), model.funnel(0).peek());
        assertEquals(0, source.instants.size(), "a backend that is not configured is not asked");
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
