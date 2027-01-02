package org.example.gtfsynq.ui.view;

import com.vaadin.flow.component.AttachEvent;
import com.vaadin.flow.component.DetachEvent;
import com.vaadin.flow.component.button.Button;
import com.vaadin.flow.component.button.ButtonVariant;
import com.vaadin.flow.component.card.Card;
import com.vaadin.flow.component.card.CardVariant;
import com.vaadin.flow.component.dialog.Dialog;
import com.vaadin.flow.component.html.Div;
import com.vaadin.flow.component.html.Span;
import com.vaadin.flow.component.orderedlayout.VerticalLayout;
import com.vaadin.flow.router.HasDynamicTitle;
import com.vaadin.flow.router.Route;
import com.vaadin.flow.signals.Signal;
import io.github.dr0idbot.vlucide.LucideIcon;
import jakarta.inject.Inject;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import org.example.gtfsynq.ui.MainLayout;
import org.example.gtfsynq.ui.client.MetricsClient;
import org.example.gtfsynq.ui.component.LastRefresh;
import org.example.gtfsynq.ui.component.PageHeader;
import org.example.gtfsynq.ui.component.metrics.MetricStatCard;
import org.example.gtfsynq.ui.component.metrics.MetricsChart;
import org.example.gtfsynq.ui.component.metrics.MetricsRangePicker;
import org.example.gtfsynq.ui.data.MetricSource;
import org.example.gtfsynq.ui.format.UiFormat;
import org.example.gtfsynq.ui.viewmodel.MetricsViewModel;
import org.example.gtfsynq.ui.viewmodel.MetricsViewModel.PanelState;

/// Charts a few cluster-wide metrics from VictoriaMetrics.
///
/// Every app pushes its metrics to the monitoring stack over OTLP, so VictoriaMetrics is the one
/// place where ingest, validation, Kafka and JVM values from all apps can be read. Most queries
/// below are the same expressions the provisioned Grafana dashboards use; the two deduplication
/// panels read the {@code gtfs.live.updates} funnel directly, one line per stage.
///
/// The cards, labels and translations are the view's; `MetricsViewModel` loads the queries and
/// decides what each reply means, and each chart renders whatever its panel signal holds. Every
/// card's header carries an expand icon that opens the same chart in a large overlay dialog.
/// Between the stat cards and the charts, the deduplication funnel shows each live kind's count
/// per stage over the selected range and the share of raw that survived to it.
@Route(value = "metrics", layout = MainLayout.class)
public class MetricsView extends VerticalLayout implements HasDynamicTitle {

    /// One card per query, in this order: the ViewModel is given the queries in the same order.
    private static final List<PanelDefinition> PANELS = List.of(
            new PanelDefinition(
                    "metrics.panel.ingest", "metrics.unit.events", "sum by (outcome) (rate(gtfs.static.ingest[5m]))"),
            new PanelDefinition(
                    "metrics.panel.validation",
                    "metrics.unit.events",
                    "sum by (result) (rate(gtfs.static.validation.feeds[5m]))"),
            new PanelDefinition(
                    "metrics.panel.tripUpdates",
                    "metrics.unit.entities",
                    "sum by (type) (rate(gtfs.sink.entities.count_sum{type=\"descriptors\"}[5m]))"),
            new PanelDefinition(
                    "metrics.panel.stopTimes",
                    "metrics.unit.entities",
                    "sum by (type) (rate(gtfs.sink.entities.count_sum{type=\"stop_times\"}[5m]))"),
            new PanelDefinition(
                    "metrics.panel.tripUpdatesDedup",
                    "metrics.unit.entities",
                    "sum by (stage) (rate(gtfs.live.updates{kind=\"trip_update\"}[5m]))"),
            new PanelDefinition(
                    "metrics.panel.stopTimesDedup",
                    "metrics.unit.entities",
                    "sum by (stage) (rate(gtfs.live.updates{kind=\"stop_time_update\"}[5m]))"),
            new PanelDefinition(
                    "metrics.panel.kafkaLag",
                    "metrics.unit.messages",
                    "sum by (consumergroup) (kafka_consumergroup_lag)"),
            new PanelDefinition(
                    "metrics.panel.heap",
                    "metrics.unit.bytes",
                    "sum by (application) (jvm.memory.used{area=\"heap\"})"),
            new PanelDefinition("metrics.panel.rss", "metrics.unit.bytes", "sum by (application) (process.memory.rss)"),
            new PanelDefinition(
                    "metrics.panel.largestTables",
                    "metrics.unit.bytes",
                    "topk(10, gtfsynq_table_total_bytes{datname=\"gtfsynq\"})",
                    Summary.MAXIMUM),
            new PanelDefinition(
                    "metrics.panel.largestIndexes",
                    "metrics.unit.bytes",
                    "topk(10, gtfsynq_table_index_bytes{datname=\"gtfsynq\"})",
                    Summary.MAXIMUM),
            new PanelDefinition(
                    "metrics.panel.dbBackends",
                    "metrics.unit.connections",
                    "sum by (datname) (pg_stat_database_numbackends{datname=\"gtfsynq\"})"),
            new PanelDefinition(
                    "metrics.panel.dbCacheHit",
                    "metrics.unit.percent",
                    "100 * sum by (datname) (rate(pg_stat_database_blks_hit{datname=\"gtfsynq\"}[5m])) "
                            + "/ ((sum by (datname) (rate(pg_stat_database_blks_hit{datname=\"gtfsynq\"}[5m])) "
                            + "+ sum by (datname) (rate(pg_stat_database_blks_read{datname=\"gtfsynq\"}[5m]))) > 0)"),
            new PanelDefinition(
                    "metrics.panel.dbTransactions",
                    "metrics.unit.transactionsPerSecond",
                    "label_set(rate(pg_stat_database_xact_commit{datname=\"gtfsynq\"}[5m]), 'result', 'commit') "
                            + "or label_set(rate(pg_stat_database_xact_rollback{datname=\"gtfsynq\"}[5m]), "
                            + "'result', 'rollback')"),
            new PanelDefinition(
                    "metrics.panel.dbTempBytes",
                    "metrics.unit.bytesPerSecond",
                    "sum by (datname) (rate(pg_stat_database_temp_bytes{datname=\"gtfsynq\"}[5m]))"),
            new PanelDefinition(
                    "metrics.panel.dbDeadlocks",
                    "metrics.unit.deadlocksPerSecond",
                    "sum by (datname) (rate(pg_stat_database_deadlocks{datname=\"gtfsynq\"}[5m]))"));

    /// The live deduplication funnel, one group per kind; each query counts the kind's updates per
    /// stage over the window span the model fills into `%s`.
    private static final List<FunnelDefinition> FUNNELS = List.of(
            new FunnelDefinition(
                    "metrics.funnel.tripUpdates",
                    "sum by (stage) (increase(gtfs.live.updates{kind=\"trip_update\"}[%s]))"),
            new FunnelDefinition(
                    "metrics.funnel.stopTimeUpdates",
                    "sum by (stage) (increase(gtfs.live.updates{kind=\"stop_time_update\"}[%s]))"));

    /// The stages a funnel group's cards show, in funnel order; the tag is the metric's `stage` label.
    private static final List<FunnelStage> STAGES = List.of(
            new FunnelStage("raw", "metrics.funnel.stage.raw"),
            new FunnelStage("after_stream", "metrics.funnel.stage.afterStream"),
            new FunnelStage("before_db", "metrics.funnel.stage.beforeDb"),
            new FunnelStage("after_db", "metrics.funnel.stage.afterDb"));

    private final MetricsViewModel viewModel;

    private final LastRefresh lastRefresh = new LastRefresh();

    /// The overlay dialogs, one per panel, in panel order; package-private for the view test.
    final List<Dialog> overlays = new ArrayList<>();

    @Inject
    public MetricsView(MetricsClient client) {
        viewModel = new MetricsViewModel(
                client,
                PANELS.stream().map(PanelDefinition::query).toList(),
                FUNNELS.stream().map(FunnelDefinition::query).toList());

        var refresh = new Button(getTranslation("metrics.refresh"), _ -> {
            viewModel.load();
            lastRefresh.markRefreshed();
        });
        refresh.setIcon(LucideIcon.REFRESH_CW.create());

        var range = new MetricsRangePicker(MetricsViewModel.DEFAULT_RANGE, viewModel::showRange);

        var stats = new Div();
        stats.addClassName("metrics-stats");

        var grid = new Div();
        grid.addClassName("metrics-grid");
        for (var index = 0; index < PANELS.size(); index++) {
            var definition = PANELS.get(index);
            var panel = viewModel.panel(index);

            var stat = new MetricStatCard(getTranslation(definition.titleKey()), getTranslation(definition.unitKey()));
            bindStat(stat, definition, panel);
            stats.add(stat);

            var chart = new MetricsChart();
            bind(chart, panel);

            var card = new Card();
            card.addThemeVariants(CardVariant.ELEVATED);
            card.setTitle(getTranslation(definition.titleKey()));
            card.setSubtitle(getTranslation(definition.unitKey()));
            card.setWidthFull();

            card.setHeaderSuffix(expandButton(definition, panel));
            card.add(chart);
            grid.add(card);
        }

        setSizeFull();
        add(PageHeader.create(lastRefresh, range, refresh), stats, funnelSection(), grid);
        setFlexGrow(1, grid);
    }

    /// The deduplication funnel between the stat cards and the charts: per live kind, one card per
    /// stage with its count over the selected range and the share of raw that survived to it.
    private Div funnelSection() {
        var section = new Div();
        section.addClassName("metrics-funnel");
        for (var funnelIndex = 0; funnelIndex < FUNNELS.size(); funnelIndex++) {
            var definition = FUNNELS.get(funnelIndex);
            var state = viewModel.funnel(funnelIndex);

            var title = new Span(getTranslation(definition.titleKey()));
            title.addClassName("metrics-funnel-title");

            var cards = new Div();
            cards.addClassName("metrics-funnel-cards");
            for (var stageIndex = 0; stageIndex < STAGES.size(); stageIndex++) {
                var stage = STAGES.get(stageIndex);
                // The bindings outlive the loop iteration, so they capture a copy of the index.
                var index = stageIndex;
                var card = new MetricStatCard(getTranslation(stage.labelKey()), "");
                card.bindValue(state.map(value -> funnelValue(value, index)));
                card.bindDetail(state.map(value -> funnelDetail(value, index)));
                cards.add(card);
            }
            section.add(title, cards);
        }
        return section;
    }

    /// The count a funnel card shows for one stage: the stage series' single point, or zero when
    /// its counter did not move in the range.
    private String funnelValue(PanelState state, int stageIndex) {
        return switch (state) {
            case PanelState.Loaded loaded -> UiFormat.count(Math.round(stageCount(loaded.series(), stageIndex)));
            case PanelState.Loading _ -> "…";
            case PanelState.Idle _, PanelState.Empty _, PanelState.Failed _, PanelState.Disabled _ ->
                UiFormat.NOT_AVAILABLE;
        };
    }

    /// The share of raw a funnel card shows; the raw card names the range the counts cover instead.
    private String funnelDetail(PanelState state, int stageIndex) {
        if (!(state instanceof PanelState.Loaded loaded)) {
            return state instanceof PanelState.Loading ? "" : UiFormat.NOT_AVAILABLE;
        }
        if (stageIndex == 0) {
            return getTranslation("metrics.funnel.inRange");
        }
        var raw = stageCount(loaded.series(), 0);
        if (raw <= 0) {
            return UiFormat.NOT_AVAILABLE;
        }
        var share = String.format(Locale.ROOT, "%.1f%%", 100.0 * stageCount(loaded.series(), stageIndex) / raw);
        return getTranslation("metrics.funnel.ofRaw", share);
    }

    /// The count one stage contributed: its series' only point, or zero when the stage has no
    /// series because its counter did not move in the range.
    private static double stageCount(List<MetricSource.Series> series, int stageIndex) {
        var tag = STAGES.get(stageIndex).tag();
        for (var entry : series) {
            if (entry.name().equals(tag) && !entry.points().isEmpty()) {
                return entry.points().getLast().value();
            }
        }
        return 0;
    }

    /// The chart redraws itself from its panel signal; the binding lives as long as the chart and
    /// is inactive while the view is detached.
    private void bind(MetricsChart chart, Signal<PanelState> panel) {
        Signal.effect(chart, () -> render(chart, panel.get()));
    }

    /// A top-row summary card follows the same panel signal as its chart and shows the total of
    /// the latest point of every series.
    private void bindStat(MetricStatCard stat, PanelDefinition definition, Signal<PanelState> panel) {
        stat.bindValue(panel.map(state -> statValue(definition, Objects.requireNonNull(state))));
    }

    private static String statValue(PanelDefinition definition, PanelState state) {
        return switch (state) {
            case PanelState.Loaded loaded ->
                formatSummary(definition.unitKey(), latestValue(definition, loaded.series()));
            case PanelState.Loading _ -> "…";
            case PanelState.Idle _, PanelState.Empty _, PanelState.Failed _, PanelState.Disabled _ ->
                UiFormat.NOT_AVAILABLE;
        };
    }

    private static double latestValue(PanelDefinition definition, List<MetricSource.Series> series) {
        return definition.summary() == Summary.MAXIMUM ? latestMaximum(series) : latestTotal(series);
    }

    /// The sum of the newest point of each series: a total across outcomes, apps or consumer groups.
    private static double latestTotal(List<MetricSource.Series> series) {
        double total = 0;
        for (var entry : series) {
            if (!entry.points().isEmpty()) {
                total += entry.points().getLast().value();
            }
        }
        return total;
    }

    /// The largest newest value, used by the top-10 storage panels so their card names the biggest
    /// relation instead of adding all ten relations together.
    static double latestMaximum(List<MetricSource.Series> series) {
        double maximum = 0;
        for (var entry : series) {
            if (!entry.points().isEmpty()) {
                maximum = Math.max(maximum, entry.points().getLast().value());
            }
        }
        return maximum;
    }

    private static String formatSummary(String unitKey, double value) {
        if ("metrics.unit.bytes".equals(unitKey) || "metrics.unit.bytesPerSecond".equals(unitKey)) {
            return UiFormat.bytes(Math.round(value));
        }
        if ("metrics.unit.messages".equals(unitKey) || "metrics.unit.connections".equals(unitKey)) {
            return UiFormat.count(Math.round(value));
        }
        if ("metrics.unit.percent".equals(unitKey)) {
            return String.format(Locale.ROOT, "%.1f%%", value);
        }
        return String.format(Locale.ROOT, "%.1f", value);
    }

    /// The expand icon in a card's header suffix; clicking it opens the panel's overlay dialog.
    private Button expandButton(PanelDefinition definition, Signal<PanelState> panel) {
        var dialog = overlayDialog(definition, panel);

        var expand = new Button(LucideIcon.MAXIMIZE.create());
        expand.addThemeVariants(ButtonVariant.TERTIARY, ButtonVariant.SMALL);
        expand.addClassName("metrics-expand");

        var label = getTranslation("metrics.expand", getTranslation(definition.titleKey()));
        expand.setAriaLabel(label);
        expand.setTooltipText(label);

        expand.addClickListener(_ -> dialog.open());
        return expand;
    }

    /// The large, resizable overlay a card's expand icon opens: the panel's chart at full dialog
    /// size, bound to the same panel signal as the card's chart, so the two always show the same
    /// state. The binding is inactive while the dialog is closed, so the overlay repaints on
    /// every attach as well.
    ///
    /// The dialog's own content padding insets the chart, so the axes never touch the dialog
    /// edge, and the width and height are capped so a phone gets most of the viewport while a tall
    /// desktop monitor does not stretch the chart out of proportion.
    private Dialog overlayDialog(PanelDefinition definition, Signal<PanelState> panel) {
        var dialog = new Dialog();
        dialog.setHeaderTitle(getTranslation(definition.titleKey()));
        // The card shows the unit as its subtitle. A dialog header has no subtitle slot, so the
        // unit follows the title in the header content, before the close button at its end.
        dialog.setHeadingLevel(2);
        var unit = new Span(getTranslation(definition.unitKey()));
        unit.addClassName("metrics-overlay-unit");
        dialog.getHeader().add(unit, closeButton(dialog));

        dialog.setWidth("min(90vw, 72rem)");
        dialog.setHeight("min(80vh, 46rem)");
        dialog.setResizable(true);

        var overlay = new MetricsChart();
        overlay.setSizeFull();
        bind(overlay, panel);
        dialog.add(overlay);

        // A closed dialog detaches its content, and closing it makes the browser drop the canvas
        // the binding built. The binding only runs again when the panel signal changes, which
        // nothing does while the overlay is closed, so a reopened chart would stay blank: every
        // attach repaints it from the current state instead. Attaching is the moment the chart is
        // back in the DOM, so the script that builds the canvas reaches the browser.
        overlay.addAttachListener(_ -> render(overlay, panel.peek()));

        overlays.add(dialog);
        return dialog;
    }

    /// The close icon that ends an overlay's header. A dialog has no close button of its own, and
    /// clicking the backdrop or pressing Esc is not discoverable, so the header carries one.
    private Button closeButton(Dialog dialog) {
        var close = new Button(LucideIcon.X.create(), _ -> dialog.close());
        close.addThemeVariants(ButtonVariant.TERTIARY, ButtonVariant.SMALL);

        var label = getTranslation("metrics.close");
        close.setAriaLabel(label);
        close.setTooltipText(label);
        return close;
    }

    /// Turns a panel state into what the chart shows. Runs on the UI thread, so translations and
    /// component updates are allowed here.
    private void render(MetricsChart chart, PanelState state) {
        switch (state) {
            case PanelState.Loaded loaded -> chart.show(loaded.series());
            case PanelState.Empty _ -> chart.showEmpty(getTranslation("metrics.empty"));
            case PanelState.Failed failed -> chart.showFailed(getTranslation("metrics.error.load", failed.message()));
            case PanelState.Disabled _ -> chart.showFailed(getTranslation("metrics.disabled"));
            // One spinner for both: idle is a panel no load has reached yet, which a user cannot
            // tell apart from one that is on its way.
            case PanelState.Idle _, PanelState.Loading _ -> chart.showLoading();
        }
    }

    @Override
    protected void onAttach(AttachEvent attachEvent) {
        super.onAttach(attachEvent);
        viewModel.load();
        lastRefresh.markRefreshed();
    }

    @Override
    protected void onDetach(DetachEvent detachEvent) {
        // A dialog opened from this view is attached to the UI, not to the view, so navigating
        // away would leave it open over the next view.
        overlays.forEach(dialog -> {
            if (dialog.isOpened()) {
                dialog.close();
            }
        });

        super.onDetach(detachEvent);
    }

    @Override
    public String getPageTitle() {
        return getTranslation("document.title", getTranslation("page.metrics.title"));
    }

    /// A card's labels, query and the way its stat card summarizes the latest series values.
    private record PanelDefinition(String titleKey, String unitKey, String query, Summary summary) {

        PanelDefinition(String titleKey, String unitKey, String query) {
            this(titleKey, unitKey, query, Summary.TOTAL);
        }
    }

    private enum Summary {
        TOTAL,
        MAXIMUM
    }

    /// A funnel group's title and the instant query template behind its cards.
    private record FunnelDefinition(String titleKey, String query) {}

    /// One funnel stage: the metric's `stage` label and the card title's translation key.
    private record FunnelStage(String tag, String labelKey) {}
}
