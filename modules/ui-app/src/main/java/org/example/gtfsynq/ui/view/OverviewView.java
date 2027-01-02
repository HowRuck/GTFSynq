package org.example.gtfsynq.ui.view;

import com.vaadin.flow.component.Component;
import com.vaadin.flow.component.UI;
import com.vaadin.flow.component.html.Div;
import com.vaadin.flow.component.html.H2;
import com.vaadin.flow.component.notification.Notification;
import com.vaadin.flow.component.orderedlayout.FlexComponent.Alignment;
import com.vaadin.flow.component.orderedlayout.FlexComponent.JustifyContentMode;
import com.vaadin.flow.component.orderedlayout.HorizontalLayout;
import com.vaadin.flow.component.orderedlayout.VerticalLayout;
import com.vaadin.flow.router.HasDynamicTitle;
import com.vaadin.flow.router.Route;
import com.vaadin.flow.router.RouterLink;
import com.vaadin.flow.signals.Signal;
import com.vaadin.flow.signals.local.ValueSignal;
import jakarta.inject.Inject;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.function.ToLongFunction;
import java.util.stream.Collectors;
import org.example.gtfsynq.shared.protocol.query.StaticFeed;
import org.example.gtfsynq.ui.MainLayout;
import org.example.gtfsynq.ui.client.GtfsQueryClient;
import org.example.gtfsynq.ui.component.LastRefresh;
import org.example.gtfsynq.ui.component.overview.FeedHealthTile;
import org.example.gtfsynq.ui.component.overview.StatCard;
import org.example.gtfsynq.ui.data.DataAccessException;
import org.example.gtfsynq.ui.data.OverviewSnapshot;
import org.example.gtfsynq.ui.format.TripStatus;
import org.example.gtfsynq.ui.format.UiFormat;
import org.example.gtfsynq.ui.support.BackgroundLoads;
import org.example.gtfsynq.ui.support.Polling;

/// Landing page: row counts, trip update freshness and one health tile per feed.
@Route(value = "", layout = MainLayout.class)
public class OverviewView extends VerticalLayout implements HasDynamicTitle {

    /// Counts, freshness and feed health refresh on the same cadence as the Feeds and Live pages.
    private static final int POLL_INTERVAL_MS = 60_000;

    /// Trip updates younger than this are fresh; older ones are shown as an amber warning.
    private static final Duration FRESH_WITHIN = Duration.ofSeconds(60);

    private static final Duration SECONDS_LABEL_LIMIT = Duration.ofMinutes(2);

    /// Feeds shown as tiles; a deployment with more feeds than this shows the first page only.
    private static final int TILE_LIMIT = 100;

    private final GtfsQueryClient client;

    /// One value per poll, so every card reads the same numbers; {@code null} until the first load.
    private final ValueSignal<OverviewSnapshot> snapshot = new ValueSignal<>(null);

    private final StatCard staticFeedsCard = new StatCard(getTranslation("overview.stats.staticFeeds"));

    private final StatCard routesCard = new StatCard(getTranslation("overview.stats.routes"));

    private final StatCard stopsCard = new StatCard(getTranslation("overview.stats.stops"));

    private final StatCard tripsCard = new StatCard(getTranslation("overview.stats.trips"));

    private final StatCard realtimeFeedsCard = new StatCard(getTranslation("overview.stats.realtimeFeeds"));

    private final StatCard liveTripUpdatesCard = new StatCard(getTranslation("overview.stats.liveTripUpdates"));

    private final StatCard liveStopTimeUpdatesCard = new StatCard(getTranslation("overview.stats.liveStopTimeUpdates"));

    private final StatCard freshnessCard = new StatCard(getTranslation("overview.stats.lastTripUpdate"));

    private final Div staticTiles = new Div();

    private final Div realtimeTiles = new Div();

    private final LastRefresh lastRefresh = new LastRefresh();

    @Inject
    public OverviewView(GtfsQueryClient client) {
        this.client = client;
        setSizeFull();

        staticTiles.addClassName("feed-tile-grid");
        realtimeTiles.addClassName("feed-tile-grid");

        var header = new HorizontalLayout(lastRefresh);
        header.setPadding(false);
        header.setWidthFull();
        header.setJustifyContentMode(JustifyContentMode.END);

        var staticSection = section(
                getTranslation("overview.section.static"),
                feedsLink(),
                statGrid(staticFeedsCard, routesCard, stopsCard, tripsCard),
                staticTiles);
        var realtimeSection = section(
                getTranslation("overview.section.realtime"),
                feedsLink(),
                statGrid(realtimeFeedsCard, liveTripUpdatesCard, liveStopTimeUpdatesCard, freshnessCard),
                realtimeTiles);

        add(header, staticSection, realtimeSection);
        bindCards();
        // Counts, freshness and feed health follow the same cadence as the other pages.
        Polling.whileAttached(this, POLL_INTERVAL_MS, this::loadStats);
    }

    /// Binds each card to the snapshot, so a load writes one value and the cards update themselves.
    /// Everything the bindings read here runs on the UI thread, where `getTranslation` has a locale.
    private void bindCards() {
        staticFeedsCard.bindCount(count(OverviewSnapshot::staticFeeds));
        staticFeedsCard.bindDetail(snapshot.map(value -> value == null ? "" : healthText(value.staticHealth())));
        realtimeFeedsCard.bindCount(count(OverviewSnapshot::realtimeFeeds));
        realtimeFeedsCard.bindDetail(snapshot.map(value -> value == null ? "" : healthText(value.realtimeHealth())));
        routesCard.bindCount(count(OverviewSnapshot::routes));
        stopsCard.bindCount(count(OverviewSnapshot::stops));
        tripsCard.bindCount(count(OverviewSnapshot::trips));
        liveTripUpdatesCard.bindCount(count(OverviewSnapshot::liveTripUpdates));
        liveStopTimeUpdatesCard.bindCount(count(OverviewSnapshot::liveStopTimeUpdates));
        freshnessCard.bindText(snapshot.map(this::freshness));
    }

    /// A card's count: the number and how it reads, or nothing until the first snapshot arrives.
    private Signal<StatCard.Count> count(ToLongFunction<OverviewSnapshot> field) {
        return snapshot.map(value -> {
            if (value == null) {
                return null;
            }
            var number = field.applyAsLong(value);
            return new StatCard.Count(number, UiFormat.count(number));
        });
    }

    private static Div statGrid(StatCard... cards) {
        var grid = new Div(cards);
        grid.addClassName("stat-grid");
        return grid;
    }

    /// A heading row with the section's link, then its content.
    private static VerticalLayout section(String title, Component link, Component... content) {
        var header = new HorizontalLayout(new H2(title), link);
        header.setPadding(false);
        header.setWidthFull();
        header.setAlignItems(Alignment.CENTER);
        header.setJustifyContentMode(JustifyContentMode.BETWEEN);

        var layout = new VerticalLayout(header);
        layout.add(content);
        layout.setPadding(false);
        layout.setSpacing(true);
        layout.setWidthFull();
        return layout;
    }

    private Component feedsLink() {
        return new RouterLink(getTranslation("overview.link.allFeeds"), FeedsView.class);
    }

    /// Loads the counts and the feed list off the session-lock thread.
    ///
    /// The overview query scans several tables, so running it on the request thread would hold
    /// the Vaadin session lock until the backend answers. That delay also stalls the push handshake,
    /// which then trips Vert.x's blocked-thread checker.
    private void loadStats(UI ui) {
        CompletableFuture.runAsync(
                () -> {
                    OverviewSnapshot loaded = null;
                    List<StaticFeed> feeds = null;
                    DataAccessException failure = null;
                    try {
                        loaded = client.overview();
                    } catch (DataAccessException e) {
                        failure = e;
                    }
                    try {
                        feeds = client.staticFeeds(0, TILE_LIMIT, true, null, null, null, "feedId", "asc")
                                .items();
                    } catch (DataAccessException e) {
                        failure = e;
                    }

                    // Local signals are thread-safe: the cards' effects are queued to the UI thread. Only the
                    // tiles, which are components, are built inside ui.access.
                    if (loaded != null) {
                        snapshot.set(loaded);
                    }
                    var loadedSnapshot = loaded;
                    var loadedFeeds = feeds;
                    var error = failure;
                    ui.access(() -> {
                        if (loadedFeeds != null) {
                            showTiles(loadedFeeds);
                        }
                        if (error != null) {
                            Notification.show(
                                    getTranslation("overview.error.load", error.getMessage()),
                                    5000,
                                    Notification.Position.BOTTOM_END);
                        }
                        if (loadedSnapshot != null || loadedFeeds != null) {
                            lastRefresh.markRefreshed();
                        }
                    });
                },
                BackgroundLoads.executor());
    }

    /// "12 healthy · 1 warning · 0 error", with the feeds never polled appended when there are any.
    private String healthText(OverviewSnapshot.FeedHealth health) {
        var text = getTranslation("overview.health.summary", health.healthy(), health.warning(), health.error());
        return health.unknown() > 0 ? text + " · " + getTranslation("overview.health.unknown", health.unknown()) : text;
    }

    /// Replaces the tiles; each tile is built here, on the UI thread, so its translations resolve.
    /// Realtime endpoints that share a feed id — one source polling several operators — are told
    /// apart by the endpoint label derived from their source URL.
    private void showTiles(List<StaticFeed> feeds) {
        var now = Instant.now();
        staticTiles.removeAll();
        realtimeTiles.removeAll();
        var endpointsPerFeed = feeds.stream()
                .filter(OverviewView::isRealtime)
                .collect(Collectors.groupingBy(StaticFeed::getFeedId, Collectors.counting()));
        for (var feed : feeds) {
            var tiles = isRealtime(feed) ? realtimeTiles : staticTiles;
            if (isRealtime(feed) && endpointsPerFeed.getOrDefault(feed.getFeedId(), 0L) > 1) {
                tiles.add(new FeedHealthTile(feed, now, UiFormat.endpointLabel(feed.getSourceUrl())));
            } else {
                tiles.add(new FeedHealthTile(feed, now));
            }
        }
    }

    private static boolean isRealtime(StaticFeed feed) {
        return "realtime".equals(feed.getKind());
    }

    /// How long ago the newest trip update arrived, coloured by how stale it is.
    ///
    /// The age is taken against the moment the snapshot was read, so the card never reads the clock
    /// itself and its value is a function of the snapshot alone.
    private StatCard.Text freshness(OverviewSnapshot value) {
        if (value == null) {
            return null;
        }
        var age = value.tripUpdateAge().orElse(null);
        if (age == null) {
            return new StatCard.Text(getTranslation("overview.freshness.none"), "error");
        }
        var text = age.compareTo(SECONDS_LABEL_LIMIT) < 0
                ? getTranslation("overview.age.seconds", Math.max(0, age.toSeconds()))
                : getTranslation("overview.age.minutes", age.toMinutes());
        return new StatCard.Text(text, tone(age));
    }

    private static String tone(Duration age) {
        if (age.compareTo(FRESH_WITHIN) < 0) {
            return "ok";
        }
        return age.compareTo(TripStatus.STALE_AFTER) < 0 ? "warning" : "error";
    }

    @Override
    public String getPageTitle() {
        return getTranslation("document.title", getTranslation("page.overview.title"));
    }
}
