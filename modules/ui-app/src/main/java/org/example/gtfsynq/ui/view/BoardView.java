package org.example.gtfsynq.ui.view;

import com.vaadin.flow.component.button.Button;
import com.vaadin.flow.component.combobox.ComboBox;
import com.vaadin.flow.component.combobox.ComboBoxVariant;
import com.vaadin.flow.component.html.H3;
import com.vaadin.flow.component.html.Span;
import com.vaadin.flow.component.orderedlayout.HorizontalLayout;
import com.vaadin.flow.component.orderedlayout.VerticalLayout;
import com.vaadin.flow.component.tabs.Tab;
import com.vaadin.flow.component.tabs.Tabs;
import com.vaadin.flow.data.provider.Query;
import com.vaadin.flow.router.HasDynamicTitle;
import com.vaadin.flow.router.Route;
import com.vaadin.flow.signals.Signal;
import jakarta.inject.Inject;
import java.text.MessageFormat;
import java.util.List;
import java.util.stream.Stream;
import org.example.gtfsynq.shared.protocol.query.StopCluster;
import org.example.gtfsynq.ui.MainLayout;
import org.example.gtfsynq.ui.client.GtfsQueryClient;
import org.example.gtfsynq.ui.component.LastRefresh;
import org.example.gtfsynq.ui.component.PageHeader;
import org.example.gtfsynq.ui.component.UiComponents;
import org.example.gtfsynq.ui.component.grid.BoardGrid;
import org.example.gtfsynq.ui.data.BoardDirection;
import org.example.gtfsynq.ui.data.PageQuery;
import org.example.gtfsynq.ui.viewmodel.BoardViewModel;
import org.example.gtfsynq.ui.viewmodel.BoardViewModel.BoardState;

/// The live departure and arrival board of one merged stop cluster.
///
/// The search box asks the cluster list for station-level name matches as the user types;
/// picking a station loads the predictions at its whole station family across feeds, so one
/// board answers for every platform and every feed that serves the physical stop. `BoardViewModel`
/// owns the window and the load rules; the view owns the controls, the columns and the translations.
@Route(value = "board", layout = MainLayout.class)
public class BoardView extends VerticalLayout implements HasDynamicTitle {

    /// Shorter terms are ignored, matching the search filter everywhere else in the console.
    private static final int MIN_SEARCH_LENGTH = 3;

    private final BoardViewModel viewModel;
    private final BoardGrid board;
    private final H3 heading;
    private final Span status;
    private final HorizontalLayout loading;
    private final String loadErrorPattern;
    private final LastRefresh lastRefresh = new LastRefresh();

    @Inject
    public BoardView(GtfsQueryClient client) {
        viewModel = new BoardViewModel(client);
        // Resolve the localised pattern on the UI thread; the effects may run during a load.
        loadErrorPattern = getTranslation("grid.error.load", "{0}");

        var station = stationSearch(client);
        var direction = directionTabs();
        var refresh = new Button(getTranslation("board.refresh"), _ -> {
            viewModel.load();
            lastRefresh.markRefreshed();
        });

        board = new BoardGrid();
        heading = new H3();
        status = new Span();
        status.getElement().setAttribute("aria-live", "polite");
        loading = UiComponents.loadingIndicator(this, "board.loading");
        loading.setVisible(false);

        setSizeFull();
        add(PageHeader.create(lastRefresh, station, direction, refresh), heading, status, loading, board);
        setFlexGrow(1, board);

        Signal.effect(heading, this::renderHeading);
        Signal.effect(board, () -> renderBoard(viewModel.board().get()));
        Signal.effect(status, () -> renderStatus(viewModel.board().get()));
    }

    /// The station picker: station-level name matches from the merged cluster list, fetched as
    /// the user types; platforms fold into their parent station.
    private ComboBox<StopCluster> stationSearch(GtfsQueryClient client) {
        var station = new ComboBox<StopCluster>();
        var placeholder = getTranslation("filter.search.placeholder");
        station.setPlaceholder(placeholder);
        station.getElement().setAttribute("aria-label", placeholder);
        station.setClearButtonVisible(true);
        station.setAllowCustomValue(false);
        station.setWidth("22rem");
        station.addThemeVariants(ComboBoxVariant.SMALL);
        station.setItemLabelGenerator(cluster -> cluster.getStopName() + " · " + cluster.getCanonicalFeed());
        station.setItems(query -> fetchClusters(client, query));
        station.addValueChangeListener(event -> pickStation(event.getValue()));
        return station;
    }

    /// One page of name matches for the typed filter. The page and limit are read before the
    /// early return: Vaadin's callback provider requires the limit to be read on every fetch,
    /// also when the filter asks for nothing.
    private Stream<StopCluster> fetchClusters(GtfsQueryClient client, Query<StopCluster, String> query) {
        var page = query.getPage();
        var limit = query.getLimit();
        var filter = query.getFilter().orElse("").strip();
        if (filter.length() < MIN_SEARCH_LENGTH) {
            return Stream.empty();
        }
        return client
                .stationClusters(
                        new PageQuery(null, filter, null, null, null, null, null, null, page, limit, "stopName", false))
                .items()
                .stream();
    }

    private void pickStation(StopCluster cluster) {
        if (cluster == null) {
            viewModel.clearStation();
            return;
        }
        viewModel.selectStation(cluster.getStopUid(), cluster.getStopName());
        lastRefresh.markRefreshed();
    }

    private Tabs directionTabs() {
        var tabs = new Tabs(new Tab(getTranslation("board.departures")), new Tab(getTranslation("board.arrivals")));
        tabs.addSelectedChangeListener(_ -> {
            viewModel.setDirection(tabs.getSelectedIndex() == 1 ? BoardDirection.ARRIVALS : BoardDirection.DEPARTURES);
            lastRefresh.markRefreshed();
        });
        return tabs;
    }

    /// The heading names the selected station; with no selection it stays hidden — the search
    /// field above already says what to do, so no prompt sentence is needed.
    private void renderHeading() {
        var name = viewModel.stationName().get();
        heading.setText(name);
        heading.setVisible(!name.isEmpty());
    }

    /// Loading keeps the previous rows on screen; every other state replaces them.
    private void renderBoard(BoardState state) {
        switch (state) {
            case BoardState.Loaded loaded -> board.setItems(loaded.rows());
            case BoardState.Loading _ -> {}
            case BoardState.Idle _, BoardState.Empty _, BoardState.Failed _ -> board.setItems(List.of());
        }
    }

    private void renderStatus(BoardState state) {
        switch (state) {
            case BoardState.Loading _ -> showLoading();
            case BoardState.Empty _ -> show(getTranslation("board.empty"));
            case BoardState.Failed failed -> show(MessageFormat.format(loadErrorPattern, failed.message()));
            case BoardState.Idle _, BoardState.Loaded _ -> hideStatus();
        }
    }

    /// The shared loading indicator replaces the status text while a load is in flight.
    private void showLoading() {
        status.setVisible(false);
        loading.setVisible(true);
    }

    private void show(String text) {
        loading.setVisible(false);
        status.setText(text);
        status.setVisible(true);
    }

    private void hideStatus() {
        status.setVisible(false);
        loading.setVisible(false);
    }

    @Override
    public String getPageTitle() {
        return getTranslation("document.title", getTranslation("page.board.title"));
    }
}
