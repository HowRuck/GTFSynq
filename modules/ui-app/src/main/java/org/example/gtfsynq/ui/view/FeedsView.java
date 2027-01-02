package org.example.gtfsynq.ui.view;

import com.vaadin.flow.component.AttachEvent;
import com.vaadin.flow.component.DetachEvent;
import com.vaadin.flow.component.orderedlayout.VerticalLayout;
import com.vaadin.flow.data.provider.SortDirection;
import com.vaadin.flow.router.HasDynamicTitle;
import com.vaadin.flow.router.Route;
import com.vaadin.flow.shared.Registration;
import jakarta.inject.Inject;
import org.example.gtfsynq.shared.protocol.query.StaticFeed;
import org.example.gtfsynq.ui.MainLayout;
import org.example.gtfsynq.ui.client.GtfsQueryClient;
import org.example.gtfsynq.ui.component.LastRefresh;
import org.example.gtfsynq.ui.component.PageHeader;
import org.example.gtfsynq.ui.component.grid.Columns;
import org.example.gtfsynq.ui.component.grid.Filters;
import org.example.gtfsynq.ui.component.grid.GridLoadingPanel;
import org.example.gtfsynq.ui.component.grid.GtfsLazyGrid;
import org.example.gtfsynq.ui.data.PagedResult;

/// Static feeds (current revision) and polled realtime feeds (latest poll).
@Route(value = "feeds", layout = MainLayout.class)
public class FeedsView extends VerticalLayout implements HasDynamicTitle {

    /// Feed poll outcomes change on the same cadence as the live view.
    private static final int POLL_INTERVAL_MS = 60_000;

    /// While any loaded feed is mid-ingestion the grid refreshes on this cadence instead, so the
    /// ingestion badge moves through its stages without waiting a full minute per step.
    private static final int INGESTING_POLL_INTERVAL_MS = 5_000;

    private final GtfsLazyGrid<StaticFeed> table;

    private final LastRefresh lastRefresh = new LastRefresh();

    private Registration pollRegistration;

    /// Read by the grid's page loader on a background thread, so volatile.
    private volatile String kind;

    private int pollIntervalMs = POLL_INTERVAL_MS;

    @Inject
    public FeedsView(GtfsQueryClient client) {
        table = new GtfsLazyGrid<StaticFeed>(
                query -> client.staticFeeds(
                        query.page(),
                        query.size(),
                        true,
                        query.feedId(),
                        query.search(),
                        kind,
                        query.sort(),
                        query.direction()),
                "loadedAt",
                SortDirection.DESCENDING,
                Columns::feeds,
                this::trackActiveIngestions);
        var feed = Filters.feed(client::feedIds, getTranslation("filter.feed.placeholder"), table::setFeedId);
        var kindFilter = Filters.kind(
                getTranslation("filter.kind.placeholder"), value -> getTranslation("feed.kind." + value), value -> {
                    kind = value;
                    table.refresh();
                });
        var search = Filters.search(getTranslation("filter.search.placeholder"), table::setSearch);

        var panel = new GridLoadingPanel(table, table.loading());
        setSizeFull();
        add(PageHeader.create(feed, kindFilter, search, lastRefresh), panel);
        setFlexGrow(1, panel);
    }

    @Override
    protected void onAttach(AttachEvent attachEvent) {
        super.onAttach(attachEvent);
        var ui = attachEvent.getUI();
        ui.setPollInterval(pollIntervalMs);
        pollRegistration = ui.addPollListener(event -> {
            table.reload();
            lastRefresh.markRefreshed();
        });
    }

    @Override
    protected void onDetach(DetachEvent detachEvent) {
        if (pollRegistration != null) {
            pollRegistration.remove();
            pollRegistration = null;
        }
        detachEvent.getUI().setPollInterval(-1);
        super.onDetach(detachEvent);
    }

    @Override
    public String getPageTitle() {
        return getTranslation("document.title", getTranslation("page.feeds.title"));
    }

    /// Narrows the poll interval while any loaded feed is mid-ingestion and restores the slow
    /// cadence once none is. Only the loaded page is inspected, so a run on another page keeps
    /// the slow cadence until it scrolls into view. Runs on the UI thread from the grid's page
    /// hook, so the UI may be touched directly.
    ///
    /// @param page page the grid just loaded
    private void trackActiveIngestions(PagedResult<StaticFeed> page) {
        var ingesting =
                page.items().stream().anyMatch(feed -> feed.hasIngestionStage() && !feed.hasIngestionFinishedAt());
        var interval = ingesting ? INGESTING_POLL_INTERVAL_MS : POLL_INTERVAL_MS;
        if (interval == pollIntervalMs) {
            return;
        }
        pollIntervalMs = interval;
        getUI().ifPresent(ui -> ui.setPollInterval(interval));
    }
}
