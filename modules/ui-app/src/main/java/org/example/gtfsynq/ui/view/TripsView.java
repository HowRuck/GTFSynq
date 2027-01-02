package org.example.gtfsynq.ui.view;

import com.vaadin.flow.component.orderedlayout.VerticalLayout;
import com.vaadin.flow.data.provider.SortDirection;
import com.vaadin.flow.router.HasDynamicTitle;
import com.vaadin.flow.router.Route;
import jakarta.inject.Inject;
import org.example.gtfsynq.shared.protocol.query.Trip;
import org.example.gtfsynq.ui.MainLayout;
import org.example.gtfsynq.ui.client.GtfsQueryClient;
import org.example.gtfsynq.ui.component.PageHeader;
import org.example.gtfsynq.ui.component.grid.Columns;
import org.example.gtfsynq.ui.component.grid.Filters;
import org.example.gtfsynq.ui.component.grid.GridLoadingPanel;
import org.example.gtfsynq.ui.component.grid.GtfsLazyGrid;

/// Static GTFS trips and their routes and services.
@Route(value = "trips", layout = MainLayout.class)
public class TripsView extends VerticalLayout implements HasDynamicTitle {

    @Inject
    public TripsView(GtfsQueryClient client) {
        var table = new GtfsLazyGrid<Trip>(client::trips, "tripId", SortDirection.ASCENDING, Columns::trips);
        var feed = Filters.feed(client::feedIds, getTranslation("filter.feed.placeholder"), table::setFeedId);
        var direction = Filters.direction(
                getTranslation("filter.direction.placeholder"),
                value -> getTranslation("filter.direction." + value),
                table::setDirectionId);
        var search = Filters.search(getTranslation("filter.search.placeholder"), table::setSearch);

        var panel = new GridLoadingPanel(table, table.loading());
        setSizeFull();
        add(PageHeader.create(feed, direction, search), panel);
        setFlexGrow(1, panel);
    }

    @Override
    public String getPageTitle() {
        return getTranslation("document.title", getTranslation("page.trips.title"));
    }
}
