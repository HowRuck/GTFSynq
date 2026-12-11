package org.example.gtfsynq.ui.viewmodel;

import com.vaadin.flow.signals.Signal;
import com.vaadin.flow.signals.local.ValueSignal;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import org.example.gtfsynq.ui.data.MetricSource;

/// The metrics screen's panels: what each chart is showing, and the load that is allowed to change it.
///
/// The view binds a chart to one panel signal each and owns only the cards and the labels; this
/// class runs the queries, decides what a reply means, and keeps a failing panel from taking the
/// others down. Local signals are thread-safe, so the load writes its result from a background
/// thread and the charts' effects wake up on the UI thread by themselves — the view never calls
/// `UI.access()`.
public final class MetricsViewModel {

    /// The window and resolution the provisioned Grafana panels use for the same queries.
    private static final Duration LOOKBACK = Duration.ofHours(1);

    private static final Duration STEP = Duration.ofMinutes(1);

    /// What one chart is showing.
    public sealed interface PanelState {

        /// No load has run yet, so there is nothing to say about this panel.
        record Idle() implements PanelState {}

        /// A load is in flight, for this panel as for the others.
        record Loading() implements PanelState {}

        /// The series to draw; at least one of them has a point.
        record Loaded(List<MetricSource.Series> series) implements PanelState {}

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

    private final Executor executor;

    private final ValueSignal<List<PanelState>> panels;

    /// @param source the metrics backend, or a fake in a test
    /// @param queries one query per panel, in the order the view lays the panels out
    public MetricsViewModel(MetricSource source, List<String> queries) {
        this(source, queries, CompletableFuture::runAsync);
    }

    /// @param executor where the queries run; a test passes one that runs them on the calling thread
    MetricsViewModel(MetricSource source, List<String> queries, Executor executor) {
        this.source = source;
        this.queries = List.copyOf(queries);
        this.executor = executor;
        this.panels = new ValueSignal<>(repeated(new PanelState.Idle()));
    }

    /// What panel {@code index} is showing, in the order the queries were given.
    public Signal<PanelState> panel(int index) {
        return panels.map(states -> states.get(index));
    }

    /// Starts a load: every query on a background thread, then one write for all panels.
    ///
    /// A second load is dropped while one is in flight, so a click during a slow query does not
    /// stack, and it is dropped again on every attach while the first load is still running.
    /// Called from the UI thread — a click, or a view attach.
    public void load() {
        if (inFlight()) {
            return;
        }
        if (!source.enabled()) {
            panels.set(repeated(new PanelState.Disabled()));
            return;
        }
        panels.set(repeated(new PanelState.Loading()));
        executor.execute(this::query);
    }

    private boolean inFlight() {
        return panels.peek().stream().anyMatch(state -> state instanceof PanelState.Loading);
    }

    /// Runs every query, keeping a failure to its own panel, and shows them all at once so the
    /// charts update together instead of one by one.
    private void query() {
        var results = new ArrayList<PanelState>(queries.size());
        for (var query : queries) {
            try {
                results.add(PanelState.of(source.range(query, LOOKBACK, STEP)));
            } catch (RuntimeException e) {
                results.add(new PanelState.Failed(message(e)));
            }
        }
        panels.set(List.copyOf(results));
    }

    private List<PanelState> repeated(PanelState state) {
        return Collections.nCopies(queries.size(), state);
    }

    private static String message(RuntimeException e) {
        return e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
    }
}
