package org.example.gtfsynq.ui.component.grid;

import com.vaadin.flow.component.UI;
import com.vaadin.flow.component.combobox.ComboBox;
import com.vaadin.flow.component.combobox.ComboBoxVariant;
import com.vaadin.flow.component.grid.GridSortOrder;
import com.vaadin.flow.component.textfield.TextField;
import com.vaadin.flow.component.textfield.TextFieldVariant;
import com.vaadin.flow.data.provider.SortDirection;
import com.vaadin.flow.data.renderer.LitRenderer;
import com.vaadin.flow.data.value.ValueChangeMode;
import com.vaadin.flow.function.SerializableConsumer;
import com.vaadin.flow.js.JsSnippets;
import com.vaadin.flow.signals.Signal;
import java.text.MessageFormat;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.function.Supplier;
import lombok.Setter;
import org.example.gtfsynq.ui.data.DataAccessException;
import org.example.gtfsynq.ui.data.LiveTripSource;
import org.example.gtfsynq.ui.data.TripRow;
import org.example.gtfsynq.ui.support.BackgroundLoads;

/// Live trip updates as a flat table.
///
/// Each row is a live trip; selecting it opens the trip timeline and map in the detail pane
/// instead of expanding the row into a tree. Trips are loaded lazily page by page, and a poll
/// replaces the visible page while keeping the open trip highlighted.
public class LiveUpdatesGrid extends ConsoleGrid<TripRow> {

    private static final LiveTripTemplates TEMPLATES = JsSnippets.of(LiveTripTemplates.class);

    private final LiveUpdatesDataProvider provider;
    private final String loadErrorPattern;
    private String activeTripKey;
    private TripRow activeTrip;
    /// The handler invoked by the per-row open button.
    @Setter
    private SerializableConsumer<TripRow> openTripHandler = _ -> {};

    public LiveUpdatesGrid(LiveTripSource source, String defaultSort, SortDirection defaultDirection) {
        super(Columns::liveUpdates);
        // Resolve translations while the component is constructed on the UI thread; the data
        // provider and component renderers can run during a fetch, where VaadinService is absent.
        loadErrorPattern = getTranslation("grid.error.load", "{0}");
        provider = new LiveUpdatesDataProvider(
                source,
                defaultSort,
                defaultDirection,
                this::errorMessage,
                BackgroundLoads.executor(),
                this::isAttached);

        // Rows open the trip detail pane, so they read as clickable.
        addClassName("live-trips");
        openTripColumn();

        // The open trip stays marked while the polling view reloads the page underneath it.
        setPartNameGenerator(
                trip -> activeTripKey != null && activeTripKey.equals(tripKey(trip)) ? "active-trip" : null);

        inlineFilters(source);
        setItems(provider);
        getColumns().stream()
                .filter(column -> defaultSort.equals(column.getKey()))
                .findFirst()
                .ifPresent(column -> sort(List.of(new GridSortOrder<>(column, defaultDirection))));
    }

    /// Applies a feed filter.
    public void setFeedId(String value) {
        if (provider.setFeedId(value)) {
            refresh();
        }
    }

    /// Applies an agency filter.
    public void setAgency(String value) {
        if (provider.setAgency(value)) {
            refresh();
        }
    }

    /// Applies a route-id filter.
    public void setRoute(String value) {
        if (provider.setRoute(value)) {
            refresh();
        }
    }

    /// Applies a GTFS route-type filter.
    public void setRouteType(Integer value) {
        if (provider.setRouteType(value)) {
            refresh();
        }
    }

    /// Adds a filter row inside the grid header: feed and agency selectors, a route-id field and a
    /// route-type selector, all applied server-side by the data provider.
    private void inlineFilters(LiveTripSource source) {
        var filters = appendHeaderRow();
        filters.getCell(getColumnByKey("feed")).setComponent(feedFilter(source));
        filters.getCell(getColumnByKey("agency")).setComponent(agencyFilter(source));
        filters.getCell(getColumnByKey("routeId")).setComponent(routeFilter());
        filters.getCell(getColumnByKey("routeType")).setComponent(routeTypeFilter());
    }

    private ComboBox<String> feedFilter(LiveTripSource source) {
        var feed = select(getTranslation("filter.feed.placeholder"), this::setFeedId);
        loadAsync(source::feedIds, feed);
        return feed;
    }

    private ComboBox<String> agencyFilter(LiveTripSource source) {
        var agency = select(getTranslation("filter.agency.placeholder"), this::setAgency);
        loadAsync(() -> source.agencyNames(null), agency);
        return agency;
    }

    private ComboBox<Integer> routeTypeFilter() {
        var routeType = select(getTranslation("filter.routeType.placeholder"), this::setRouteType);
        routeType.setItems(Filters.ROUTE_TYPES);
        routeType.setItemLabelGenerator(type -> getTranslation("filter.routeType." + type));
        return routeType;
    }

    private TextField routeFilter() {
        var route = new TextField();
        route.setPlaceholder(getTranslation("filter.route.placeholder"));
        route.setAriaLabel(getTranslation("filter.route.placeholder"));
        route.setClearButtonVisible(true);
        route.setWidthFull();
        route.addThemeVariants(TextFieldVariant.SMALL);
        route.setValueChangeMode(ValueChangeMode.LAZY);
        route.setValueChangeTimeout(250);
        route.addValueChangeListener(event -> setRoute(event.getValue()));
        return route;
    }

    private <T> ComboBox<T> select(String placeholder, java.util.function.Consumer<T> onChange) {
        var select = new ComboBox<T>();
        select.setPlaceholder(placeholder);
        select.setAriaLabel(placeholder);
        select.setClearButtonVisible(true);
        select.setAllowCustomValue(false);
        select.setWidthFull();
        select.addThemeVariants(ComboBoxVariant.SMALL);
        select.addValueChangeListener(event -> onChange.accept(event.getValue()));
        return select;
    }

    private <T> void loadAsync(Supplier<List<T>> loader, ComboBox<T> target) {
        var ui = UI.getCurrent();
        if (ui == null) {
            return;
        }
        CompletableFuture.runAsync(
                () -> {
                    try {
                        var items = loader.get();
                        ui.access(() -> target.setItems(items));
                    } catch (DataAccessException ignored) {
                        // The grid shows the gRPC failure; an empty selector is enough here.
                    }
                },
                BackgroundLoads.executor());
    }

    /// Applies a search term over entity, trip and route ids.
    public void setSearch(String value) {
        if (provider.setSearch(value)) {
            refresh();
        }
    }

    /// Adds the keyboard- and screen-reader-friendly way to open a trip. Row clicks stay for mouse
    /// users; the button makes the same action reachable by tabbing through the grid.
    ///
    /// Uses {@link LitRenderer} instead of {@code addComponentColumn}: the button is rendered
    /// entirely client-side from the template, so no server-side Button component instance is
    /// created per row. At 50 rows per page that is 50 fewer component instances per render.
    /// The {@code live-trip-open} CSS class sizes the button to one text line; the {@code title}
    /// attribute provides a native browser tooltip instead of Vaadin's styled tooltip.
    ///
    /// The template is declared in {@link LiveTripTemplates} rather than passed as a string:
    /// the console runs a strict Content Security Policy, which blocks templates the browser
    /// would have to compile from a string. The label goes in as a template argument, sent once
    /// when the renderer is set up.
    private void openTripColumn() {
        var openLabel = getTranslation("live.map.openTrip");
        addColumn(LitRenderer.<TripRow>of(TEMPLATES.openTripButton(openLabel))
                        .withFunction("openTrip", trip -> openTripHandler.accept(trip)))
                .setKey("open")
                .setWidth("3.5rem")
                .setFlexGrow(0)
                .setResizable(false);
    }

    /// Marks the trip whose detail pane is open, or clears the mark when {@code null}.
    ///
    /// Only the part-name generator changes, but the rows already rendered keep their old part
    /// name until Vaadin re-renders them, so the previous and the new row are refreshed. Refreshing
    /// just those two items keeps the response that opens the detail pane fast; a full provider
    /// refresh made the grid read its page again first.
    public void setActiveTrip(TripRow trip) {
        var key = trip == null ? null : tripKey(trip);
        if (Objects.equals(activeTripKey, key)) {
            return;
        }
        var previous = activeTrip;
        activeTripKey = key;
        activeTrip = trip;
        // Refresh only the two affected rows. refreshAll() made the grid fetch its page again,
        // which delayed the response that carries the detail pane's loading state.
        var provider = getDataProvider();
        if (previous != null) {
            provider.refreshItem(previous);
        }
        if (trip != null) {
            provider.refreshItem(trip);
        }
    }

    /// Whether the grid waits for its first rows: true until the first page lands, and again
    /// after a filter change drops the cached pages. Polls and scroll loads keep it false,
    /// because cached rows stay on screen while they reload. The view binds its loading overlay
    /// to this signal.
    public Signal<Boolean> loading() {
        return provider.loading();
    }

    /// Reloads the current page, keeping the open trip marked.
    ///
    /// The cached rows stay on screen while the reload runs in the background, and the cached
    /// total survives a poll: re-counting millions of live trips every minute is the expensive
    /// half of the query and the number barely moves. A filter change drops both on its own, and
    /// {@link #reload()} recounts for an explicit refresh.
    public void refresh() {
        provider.markDirty();
        provider.refreshAll();
    }

    /// Reloads the current page and counts it again, for the user's refresh button.
    public void reload() {
        provider.recount();
        provider.refreshAll();
    }

    private String errorMessage(String detail) {
        return MessageFormat.format(loadErrorPattern, detail);
    }

    private static String tripKey(TripRow trip) {
        // The update id is already the provider's item identity and is unique across feeds. Using
        // the feed id as well would make a row opened from a map marker (which has no feed id)
        // miss its own highlight until the full row arrives.
        return Long.toString(trip.tripUpdateId());
    }
}
