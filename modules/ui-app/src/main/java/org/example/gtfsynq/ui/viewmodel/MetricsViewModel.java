package org.example.gtfsynq.ui.viewmodel;

import com.vaadin.flow.signals.Signal;
import com.vaadin.flow.signals.local.ValueSignal;
import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.Executor;
import java.util.concurrent.atomic.AtomicBoolean;
import org.example.gtfsynq.ui.data.MetricRange;
import org.example.gtfsynq.ui.data.MetricSource;
import org.example.gtfsynq.ui.data.MetricWindow;
import org.example.gtfsynq.ui.support.BackgroundLoads;

/// The metrics screen's panels and funnel cards: what each is showing, and the load that is
/// allowed to change it.
///
/// The view binds a chart to one panel signal each and owns only the cards and the labels; this
/// class runs the queries, decides what a reply means, and keeps a failing panel from taking the
/// others down. Local signals are thread-safe, so the load writes its result from a background
/// thread and the charts' effects wake up on the UI thread by themselves — the view never calls
/// `UI.access()`.
///
/// The range the screen shows is part of this state: every panel is queried over the same window, so
/// their timestamps line up, and a rolling range is re-anchored at every load instead of freezing at
/// the moment it was picked. The funnel cards ask instant queries whose lookback is that window's
/// span, so their counts cover exactly the range the charts draw.
public final class MetricsViewModel {

    /// The window the screen opens with, the one the provisioned Grafana panels show for the same
    /// queries.
    public static final MetricRange DEFAULT_RANGE = MetricRange.last(Duration.ofHours(1));

    /// What one chart is showing.
    public sealed interface PanelState {

        /// No load has run yet, so there is nothing to say about this panel.
        record Idle() implements PanelState {}

        /// A load is in flight, for this panel as for the others.
        record Loading() implements PanelState {}

        /// The series to draw; at least one of them has a point.
        record Loaded(List<MetricSource.Series> series) implements PanelState {

            /// Copies the series so a caller cannot change the state through its list.
            public Loaded {
                series = List.copyOf(series);
            }
        }

        /// The query answered, but no series has a point: a gap in the data, not a failure.
        record Empty() implements PanelState {}

        /// The query failed. {@code message} is what the backend or the transport said, untranslated
        /// so that the view can put it in a sentence of its own.
        record Failed(String message) implements PanelState {}

        /// No metrics backend is configured, so there is nothing to ask.
        record Disabled() implements PanelState {}

        /// What a reply means: series worth drawing, otherwise a gap.
        static PanelState of(List<MetricSource.Series> series) {
            var hasPoints = series.stream().anyMatch(entry -> !entry.points().isEmpty());
            return hasPoints ? new Loaded(series) : new Empty();
        }
    }

    private final MetricSource source;

    private final List<String> queries;

    /// Instant query templates, one per funnel card group; `%s` takes the window span.
    private final List<String> instantQueries;

    private final Executor executor;

    private final Clock clock;

    private final ValueSignal<List<PanelState>> panels;

    private final ValueSignal<List<PanelState>> funnels;

    /// The range the screen shows; it is read by every load, so a change reaches all panels.
    private final ValueSignal<MetricRange> range;

    /// Whether a load was asked for while one was running. The running load repeats once it has
    /// written its own reply, so a range picked during a slow query is applied, and the panels never
    /// show one window's series under another window's heading.
    private final AtomicBoolean repeat = new AtomicBoolean();

    /// @param source the metrics backend, or a fake in a test
    /// @param queries one range query per chart panel, in the order the view lays the panels out
    /// @param instantQueries one instant query template per funnel group, in the view's order
    public MetricsViewModel(MetricSource source, List<String> queries, List<String> instantQueries) {
        this(source, queries, instantQueries, BackgroundLoads.executor());
    }

    /// @param executor where the queries run; a test passes one that runs them on the calling thread
    MetricsViewModel(MetricSource source, List<String> queries, List<String> instantQueries, Executor executor) {
        this(source, queries, instantQueries, executor, Clock.systemUTC());
    }

    /// @param clock the instant a rolling range ends at; a test pins it
    MetricsViewModel(
            MetricSource source, List<String> queries, List<String> instantQueries, Executor executor, Clock clock) {
        this.source = source;
        this.queries = List.copyOf(queries);
        this.instantQueries = List.copyOf(instantQueries);
        this.executor = executor;
        this.clock = clock;
        this.panels = new ValueSignal<>(repeated(queries.size(), new PanelState.Idle()));
        this.funnels = new ValueSignal<>(repeated(instantQueries.size(), new PanelState.Idle()));
        this.range = new ValueSignal<>(DEFAULT_RANGE);
    }

    /// What panel {@code index} is showing, in the order the queries were given.
    public Signal<PanelState> panel(int index) {
        return panels.map(states -> states.get(index));
    }

    /// What funnel group {@code index} is showing, in the order the instant queries were given.
    public Signal<PanelState> funnel(int index) {
        return funnels.map(states -> states.get(index));
    }

    /// Shows `range` and loads it. A preset keeps following the clock; the two instants a user picked
    /// stay where they are.
    public void showRange(MetricRange range) {
        this.range.set(range);
        load();
    }

    /// Starts a load: every query on a background thread, then one write for all panels.
    ///
    /// A load is not stacked on one that is still running, so a click during a slow query does not
    /// queue up behind it; it is repeated once instead, because it may be the user picking another
    /// range, and that has to reach the charts. Called from the UI thread — a click, a range change,
    /// or a view attach.
    public void load() {
        if (inFlight()) {
            repeat.set(true);
            return;
        }
        if (!source.enabled()) {
            panels.set(repeated(queries.size(), new PanelState.Disabled()));
            funnels.set(repeated(instantQueries.size(), new PanelState.Disabled()));
            return;
        }
        var window = range.peek().resolve(clock.instant());
        panels.set(repeated(queries.size(), new PanelState.Loading()));
        funnels.set(repeated(instantQueries.size(), new PanelState.Loading()));
        executor.execute(() -> query(window));
    }

    private boolean inFlight() {
        return panels.peek().stream().anyMatch(state -> state instanceof PanelState.Loading)
                || funnels.peek().stream().anyMatch(state -> state instanceof PanelState.Loading);
    }

    /// Runs every query over one window, keeping a failure to its own panel, and shows them all at
    /// once so the charts update together instead of one by one.
    private void query(MetricWindow window) {
        var results = new ArrayList<PanelState>(queries.size());
        for (var query : queries) {
            try {
                results.add(PanelState.of(source.range(query, window)));
            } catch (RuntimeException e) {
                results.add(new PanelState.Failed(message(e)));
            }
        }
        panels.set(List.copyOf(results));

        // A funnel count is one instant query per group, its lookback filled with the window span,
        // so the count covers exactly the range the charts draw.
        var span = promqlDuration(window.span());
        var funnelResults = new ArrayList<PanelState>(instantQueries.size());
        for (var template : instantQueries) {
            try {
                funnelResults.add(PanelState.of(source.instant(template.formatted(span), window.end())));
            } catch (RuntimeException e) {
                funnelResults.add(new PanelState.Failed(message(e)));
            }
        }
        funnels.set(List.copyOf(funnelResults));

        if (repeat.getAndSet(false)) {
            load();
        }
    }

    private List<PanelState> repeated(int size, PanelState state) {
        return Collections.nCopies(size, state);
    }

    /// The window span as a PromQL duration: whole seconds when it has them, milliseconds otherwise.
    private static String promqlDuration(Duration span) {
        var seconds = span.getSeconds();
        return seconds > 0 ? seconds + "s" : span.toMillis() + "ms";
    }

    private static String message(RuntimeException e) {
        return e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
    }
}
