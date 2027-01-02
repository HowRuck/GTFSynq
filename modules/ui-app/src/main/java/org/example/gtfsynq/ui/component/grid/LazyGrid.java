package org.example.gtfsynq.ui.component.grid;

import com.vaadin.flow.component.grid.Grid;
import com.vaadin.flow.component.grid.GridSortOrder;
import com.vaadin.flow.component.notification.Notification;
import com.vaadin.flow.data.provider.Query;
import com.vaadin.flow.data.provider.SortDirection;
import com.vaadin.flow.signals.Signal;
import com.vaadin.flow.signals.local.ValueSignal;
import java.text.MessageFormat;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.Executor;
import java.util.function.Consumer;
import java.util.stream.Stream;
import org.example.gtfsynq.ui.data.PageLoader;
import org.example.gtfsynq.ui.data.PagedResult;
import org.example.gtfsynq.ui.support.BackgroundLoads;

/// A server-backed grid that loads rows lazily through Vaadin's callback data provider, domain
/// neutral: a subclass maps its backend's query shape onto the cache keys.
///
/// The fetch callback runs on the request thread while the session lock is held, so it never
/// calls the backend: it answers from an {@link AsyncPageCache}, which runs the page query on a
/// background thread and refreshes the provider through {@code UI.access} when the page lands.
/// Navigation therefore returns with a grid that fills in over push instead of holding the
/// session lock for the whole query. The first landed page's total switches the grid from an
/// estimated to an exact item count, so a scroll page that is still loading no longer reads as
/// the end of the data and shrinks the scrollbar.
///
/// The seam a subclass implements is the query shape: {@link #key(Query)} maps a fetch to its
/// cache key and {@link #next(Object)} maps a key to the following page's key for the read-ahead.
/// Both run at fetch time, after construction, so subclass state is already initialized.
/// {@link GtfsLazyGrid} is the adapter for the GTFS {@code PageQuery} shape.
///
/// A view wraps the grid in a {@link GridLoadingPanel}, which blurs it while {@link #loading()}
/// says the first page has not landed yet.
public abstract class LazyGrid<T, K> extends ConsoleGrid<T> {

    /// The sort defaults a {@link #key(Query)} mapping falls back to when a fetch carries no sort
    /// order; the matching column is also sorted by them at construction.
    protected final String defaultSort;
    protected final SortDirection defaultDirection;

    private final AsyncPageCache<K, PagedResult<T>> pages;
    private final String loadErrorPattern;
    private final Consumer<PagedResult<T>> onPageLoaded;
    private final ValueSignal<Boolean> loading = new ValueSignal<>(true);

    private String lastError;
    private boolean pageLoaded;
    /// The total from the last landed page, or -1 while no page has landed yet. Once known, the
    /// grid switches from an estimated to an exact item count (see onPageSettled).
    private long itemCount = -1;

    public LazyGrid(
            PageLoader<T, K> loader,
            String defaultSort,
            SortDirection defaultDirection,
            Consumer<Grid<T>> columnConfigurer) {
        this(loader, defaultSort, defaultDirection, columnConfigurer, _ -> {});
    }

    /// @param onPageLoaded runs on the UI thread after each page that loaded successfully; a view
    ///     that reacts to the loaded rows (the feeds view's ingestion cadence, for example) hooks
    ///     here instead of inside the loader, which now runs on a background thread
    public LazyGrid(
            PageLoader<T, K> loader,
            String defaultSort,
            SortDirection defaultDirection,
            Consumer<Grid<T>> columnConfigurer,
            Consumer<PagedResult<T>> onPageLoaded) {
        this(loader, defaultSort, defaultDirection, columnConfigurer, onPageLoaded, BackgroundLoads.executor());
    }

    /// @param executor where the page queries run; a test passes one that runs them on the calling
    ///     thread
    LazyGrid(
            PageLoader<T, K> loader,
            String defaultSort,
            SortDirection defaultDirection,
            Consumer<Grid<T>> columnConfigurer,
            Consumer<PagedResult<T>> onPageLoaded,
            Executor executor) {
        super(columnConfigurer);
        this.defaultSort = defaultSort;
        this.defaultDirection = defaultDirection;
        this.onPageLoaded = onPageLoaded;
        // Resolve the localised pattern on the UI thread; the settled callback may run during a push.
        this.loadErrorPattern = getTranslation("grid.error.load", "{0}");
        this.pages = new AsyncPageCache<>(loader::load, executor, this::onPageSettled);

        setItems(this::fetch);
        getColumns().stream()
                .filter(column -> Objects.equals(defaultSort, column.getKey()))
                .findFirst()
                .ifPresent(column -> sort(List.of(new GridSortOrder<>(column, defaultDirection))));
    }

    /// Maps a fetch to its cache key, with the subclass's current filters applied. Runs on the
    /// request thread at fetch time, never during construction.
    protected abstract K key(Query<T, Void> query);

    /// Maps a key to the following page's key, for the read-ahead in {@link #fetch(Query)}. An
    /// adapter without a next page (a cursor query, say) may return the same key: the cache
    /// serves it as a hit and schedules nothing.
    protected abstract K next(K key);

    /// Whether the grid waits for its first page: true from construction until the first page
    /// lands, and again after a filter change drops every cached page. Scroll loads and polls
    /// keep it false, because cached rows stay on screen while they reload. A view binds its
    /// loading overlay to this signal.
    public Signal<Boolean> loading() {
        return loading.asReadonly();
    }

    /// Reloads after a filter change: drops every cached page, so the grid refills from the
    /// backend under the new filters. A subclass calls it whenever its filter state changes.
    public void refresh() {
        pages.invalidate();
        // A filter change blanks the grid, so the overlay covers it again until the first page
        // under the new filter lands. The re-fetch refreshAll triggers has not started its load
        // yet, so the signal is set directly instead of read back from the cache.
        pageLoaded = false;
        loading.set(true);
        getDataProvider().refreshAll();
    }

    /// Reloads after a poll: keeps the cached pages on screen and reloads them in the background.
    public void reload() {
        pages.markDirty();
        getDataProvider().refreshAll();
    }

    private Stream<T> fetch(Query<T, Void> query) {
        var key = key(query);
        var page = pages.get(key);
        if (page != null) {
            pageLoaded = true;
            // Read one page ahead, so a scroll usually hits the cache instead of waiting for a load.
            pages.get(next(key));
        }
        updateLoading();
        return page == null ? Stream.empty() : page.items().stream();
    }

    /// Re-evaluates the overlay from the cache's own loading state: it covers the grid only while
    /// no page has landed yet and a load is still running, so a scroll load or a poll never blurs
    /// rows that are already on screen.
    private void updateLoading() {
        loading.set(!pageLoaded && pages.isLoading());
    }

    /// Runs on the UI thread when a page load lands: refreshes the provider so push delivers the
    /// rows, hands a loaded page to the view's hook, and reports a failure once per distinct
    /// message.
    private void onPageSettled(K key, PagedResult<T> page, RuntimeException failure) {
        if (!isAttached()) {
            return;
        }
        if (failure == null) {
            pageLoaded = true;
            lastError = null;
            var countWasUnknown = itemCount < 0;
            itemCount = page.total();
            if (countWasUnknown) {
                // From the first landed total on, the grid knows the exact item count. With the
                // count unknown, the empty fetch a scroll miss answers makes the communicator
                // conclude the end of the data was reached and shrink the scrollbar until the
                // page lands; an exact count keeps the size stable while the rows fill in. The
                // callback reads the field, so a filter change keeps serving the previous total
                // until the first page under the new filter lands.
                getLazyDataView().setItemCountCallback(query -> (int) Math.min(itemCount, Integer.MAX_VALUE));
            }
            onPageLoaded.accept(page);
        } else {
            var message = failure.getMessage() == null ? failure.getClass().getSimpleName() : failure.getMessage();
            if (!message.equals(lastError)) {
                lastError = message;
                Notification.show(
                        MessageFormat.format(loadErrorPattern, message), 5000, Notification.Position.BOTTOM_END);
            }
        }
        updateLoading();
        getDataProvider().refreshAll();
    }
}
