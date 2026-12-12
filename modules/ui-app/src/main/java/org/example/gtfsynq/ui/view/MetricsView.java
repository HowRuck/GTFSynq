package org.example.gtfsynq.ui.view;

import com.vaadin.flow.component.AttachEvent;
import com.vaadin.flow.component.button.Button;
import com.vaadin.flow.component.card.Card;
import com.vaadin.flow.component.card.CardVariant;
import com.vaadin.flow.component.html.Div;
import com.vaadin.flow.component.icon.VaadinIcon;
import com.vaadin.flow.component.orderedlayout.VerticalLayout;
import com.vaadin.flow.router.HasDynamicTitle;
import com.vaadin.flow.router.Route;
import com.vaadin.flow.signals.Signal;
import jakarta.inject.Inject;
import java.util.List;
import org.example.gtfsynq.ui.MainLayout;
import org.example.gtfsynq.ui.client.MetricsClient;
import org.example.gtfsynq.ui.component.PageHeader;
import org.example.gtfsynq.ui.component.metrics.MetricsChart;
import org.example.gtfsynq.ui.viewmodel.MetricsViewModel;
import org.example.gtfsynq.ui.viewmodel.MetricsViewModel.PanelState;

/// Charts a few cluster-wide metrics from VictoriaMetrics.
///
/// Every app pushes its metrics to the monitoring stack over OTLP, so VictoriaMetrics is the one
/// place where ingest, validation, Kafka and JVM values from all apps can be read. The queries below
/// are the same expressions the provisioned Grafana dashboards use.
///
/// The cards, labels and translations are the view's; `MetricsViewModel` loads the queries and
/// decides what each reply means, and each chart renders whatever its panel signal holds.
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
                    "metrics.panel.kafkaLag",
                    "metrics.unit.messages",
                    "sum by (consumergroup) (kafka_consumergroup_lag)"),
            new PanelDefinition(
                    "metrics.panel.heap",
                    "metrics.unit.bytes",
                    "sum by (application) (jvm.memory.used{area=\"heap\"})"));

    private final MetricsViewModel viewModel;

    @Inject
    public MetricsView(MetricsClient client) {
        viewModel = new MetricsViewModel(
                client, PANELS.stream().map(PanelDefinition::query).toList());

        var refresh = new Button(getTranslation("metrics.refresh"), _ -> viewModel.load());
        refresh.setIcon(VaadinIcon.REFRESH.create());

        var grid = new Div();
        grid.addClassName("metrics-grid");
        for (var index = 0; index < PANELS.size(); index++) {
            var definition = PANELS.get(index);
            var chart = new MetricsChart();
            bind(chart, viewModel.panel(index));

            var card = new Card();
            card.addThemeVariants(CardVariant.ELEVATED);
            card.setTitle(getTranslation(definition.titleKey()));
            card.setSubtitle(getTranslation(definition.unitKey()));
            card.setWidthFull();
            card.add(chart);
            grid.add(card);
        }

        setSizeFull();
        add(PageHeader.create(refresh), grid);
        setFlexGrow(1, grid);
    }

    /// The chart redraws itself from its panel signal; the binding lives as long as the chart and
    /// is inactive while the view is detached.
    private void bind(MetricsChart chart, Signal<PanelState> panel) {
        Signal.effect(chart, () -> render(chart, panel.get()));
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
    }

    @Override
    public String getPageTitle() {
        return getTranslation("document.title", getTranslation("page.metrics.title"));
    }

    /// A card's labels and the query behind it.
    private record PanelDefinition(String titleKey, String unitKey, String query) {}
}
