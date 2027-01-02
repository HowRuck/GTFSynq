package org.example.gtfsynq.ui.view;

import com.vaadin.flow.component.html.H3;
import com.vaadin.flow.component.orderedlayout.VerticalLayout;
import com.vaadin.flow.data.provider.SortDirection;
import com.vaadin.flow.router.HasDynamicTitle;
import com.vaadin.flow.router.Route;
import jakarta.inject.Inject;
import org.example.gtfsynq.shared.protocol.query.Stop;
import org.example.gtfsynq.shared.protocol.query.StopCluster;
import org.example.gtfsynq.ui.MainLayout;
import org.example.gtfsynq.ui.client.GtfsQueryClient;
import org.example.gtfsynq.ui.component.PageHeader;
import org.example.gtfsynq.ui.component.grid.Columns;
import org.example.gtfsynq.ui.component.grid.Filters;
import org.example.gtfsynq.ui.component.grid.GridLoadingPanel;
import org.example.gtfsynq.ui.component.grid.GtfsLazyGrid;

/// Static GTFS stops and stations, plus the cross-feed merge of those stops: one cluster per
/// physical stop, as computed by the store app's stop merge. The feed and search filters drive
/// both tables; the location-type filter only applies to feed-local stops, the cluster-size
/// filter only to the merged clusters.
@Route(value = "stops", layout = MainLayout.class)
public class StopsView extends VerticalLayout implements HasDynamicTitle {

    @Inject
    public StopsView(GtfsQueryClient client) {
        var stopsTable = new GtfsLazyGrid<Stop>(client::stops, "stopName", SortDirection.ASCENDING, Columns::stops);
        var clustersTable = new GtfsLazyGrid<StopCluster>(
                client::stopClusters, "stopName", SortDirection.ASCENDING, Columns::stopClusters);
        var feed = Filters.feed(client::feedIds, getTranslation("filter.feed.placeholder"), value -> {
            stopsTable.setFeedId(value);
            clustersTable.setFeedId(value);
        });
        var locationType = Filters.locationType(
                getTranslation("filter.locationType.placeholder"),
                type -> getTranslation("filter.locationType." + type),
                stopsTable::setLocationType);
        var clusterSize = Filters.clusterSize(
                getTranslation("filter.clusterSize.placeholder"),
                preset -> getTranslation("filter.clusterSize." + preset.key()),
                clustersTable::setClusterSize);
        var search = Filters.search(getTranslation("filter.search.placeholder"), value -> {
            stopsTable.setSearch(value);
            clustersTable.setSearch(value);
        });

        var stopsPanel = new GridLoadingPanel(stopsTable, stopsTable.loading());
        var clustersPanel = new GridLoadingPanel(clustersTable, clustersTable.loading());
        setSizeFull();
        add(
                PageHeader.create(feed, locationType, clusterSize, search),
                new H3(getTranslation("stops.section.feedLocal")),
                stopsPanel,
                new H3(getTranslation("stops.section.clusters")),
                clustersPanel);
        setFlexGrow(1, stopsPanel);
        setFlexGrow(1, clustersPanel);
    }

    @Override
    public String getPageTitle() {
        return getTranslation("document.title", getTranslation("page.stops.title"));
    }
}
