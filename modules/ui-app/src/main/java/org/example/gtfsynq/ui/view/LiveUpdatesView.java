package org.example.gtfsynq.ui.view;

import com.vaadin.flow.component.AttachEvent;
import com.vaadin.flow.component.DetachEvent;
import com.vaadin.flow.component.Key;
import com.vaadin.flow.component.Shortcuts;
import com.vaadin.flow.component.UI;
import com.vaadin.flow.component.button.Button;
import com.vaadin.flow.component.dialog.Dialog;
import com.vaadin.flow.component.notification.Notification;
import com.vaadin.flow.component.orderedlayout.VerticalLayout;
import com.vaadin.flow.component.splitlayout.SplitLayout;
import com.vaadin.flow.data.provider.SortDirection;
import com.vaadin.flow.router.HasDynamicTitle;
import com.vaadin.flow.router.PreserveOnRefresh;
import com.vaadin.flow.router.Route;
import com.vaadin.flow.shared.Registration;
import io.github.dr0idbot.vlucide.LucideIcon;
import jakarta.inject.Inject;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import org.eclipse.microprofile.config.inject.ConfigProperty;
import org.example.gtfsynq.ui.MainLayout;
import org.example.gtfsynq.ui.client.GtfsQueryClient;
import org.example.gtfsynq.ui.component.LastRefresh;
import org.example.gtfsynq.ui.component.PageHeader;
import org.example.gtfsynq.ui.component.grid.GridLoadingPanel;
import org.example.gtfsynq.ui.component.grid.LiveUpdatesGrid;
import org.example.gtfsynq.ui.component.live.LiveMapPanel;
import org.example.gtfsynq.ui.component.live.TripDetailPanel;
import org.example.gtfsynq.ui.data.DataAccessException;
import org.example.gtfsynq.ui.data.MarkerSnapshot;
import org.example.gtfsynq.ui.data.StopRow;
import org.example.gtfsynq.ui.data.TripRow;
import org.example.gtfsynq.ui.support.BackgroundLoads;
import org.example.gtfsynq.ui.viewmodel.DetailViewModel;

/// Live trip updates, refreshed while the view is attached.
///
/// {@link PreserveOnRefresh} keeps the view instance across browser refreshes, so the selected
/// trip, detail pane state, map viewport, split positions and table scroll position survive a
/// refresh instead of resetting. The marker subscription set up in {@link #onAttach} stays active
/// because the view is never detached; the app-wide {@code MarkerStream} pushes the next snapshot
/// to the preserved view without re-subscription.
@Route(value = "live", layout = MainLayout.class)
@PreserveOnRefresh
public class LiveUpdatesView extends VerticalLayout implements HasDynamicTitle {

    /// Viewports up to this width get the detail pane as a dialog overlay instead of a split pane.
    static final int NARROW_VIEWPORT_PX = 640;

    private final GtfsQueryClient client;
    private final DetailViewModel detailModel = new DetailViewModel();
    private final LiveUpdatesGrid table;
    private final LiveMapPanel mapPanel;
    private final LastRefresh lastRefresh = new LastRefresh();
    private final SplitLayout layout = new SplitLayout(SplitLayout.Orientation.HORIZONTAL);
    private final TripDetailPanel detail = new TripDetailPanel();
    final Dialog detailDialog = new Dialog();
    // Whether the viewport is narrow enough for the dialog overlay; set from the client details.
    boolean mobile;
    // Set while the pane is moved between the dialog and the split, so the dialog's close event
    // is not mistaken for the user closing the pane.
    private boolean movingDetailPane;

    // Optional is the MicroProfile Config way to read a property that may be absent: an empty
    // value in application.yaml counts as absent for a plain String injection.
    @SuppressWarnings("OptionalUsedAsFieldOrParameterType")
    @ConfigProperty(name = "gtfsynq.ui.map.transport-overlay-url")
    Optional<String> transportOverlayUrl;

    @ConfigProperty(name = "gtfsynq.ui.map.transport-overlay-opacity", defaultValue = "0.55")
    double transportOverlayOpacity;

    private Registration resizeRegistration;
    private AutoCloseable markerSubscription;
    private double detailSplitPosition = 70;

    @Inject
    public LiveUpdatesView(GtfsQueryClient client) {
        this.client = client;
        table = new LiveUpdatesGrid(client, "lastSeenAt", SortDirection.DESCENDING);

        // Feed, agency, route and route type are inline header filters inside the grid.
        var refresh = new Button(getTranslation("live.refresh"), event -> refreshAll());
        refresh.setIcon(LucideIcon.REFRESH_CW.create());

        // The map and the lock that covers it are one component: the overlay exists for this map,
        // and both follow the same marker state.
        mapPanel = new LiveMapPanel(client, this::openTripFromMap, this::refreshAll);

        var tablePanel = new GridLoadingPanel(table, table.loading());
        tablePanel.setSizeFull();
        tablePanel.setMinHeight("12rem");
        table.addItemClickListener(event -> openTrip(event.getItem()));
        table.setOpenTripHandler(this::openTrip);

        detail.addCloseListener(event -> closeTrip());
        // On a narrow viewport the pane opens in a modal dialog instead of the split, so the map
        // and table keep the full width; the dialog supplies the overlay, ESC handling and focus.
        detailDialog.setCloseOnOutsideClick(false);
        detailDialog.setWidth("100%");
        detailDialog.setHeight("100%");
        detailDialog.addOpenedChangeListener(event -> {
            if (!event.isOpened()
                    && event.isFromClient()
                    && !movingDetailPane
                    && detailModel.selection().isPresent()) {
                closeTrip();
            }
        });
        Shortcuts.addShortcutListener(
                this,
                event -> {
                    if (detailModel.selection().isPresent()) {
                        closeTrip();
                    }
                },
                Key.ESCAPE);

        var split = new SplitLayout(mapPanel, tablePanel);
        split.setOrientation(SplitLayout.Orientation.VERTICAL);
        split.setSizeFull();
        split.setSplitterPosition(50);

        // The detail pane sits next to the map and the table, full height. The horizontal splitter
        // between the overview and the detail is draggable, like the one between the map and table.
        layout.addToPrimary(split);
        layout.setSizeFull();
        // No detail content yet, so there is nothing to resize; the class hides the empty splitter.
        layout.addClassName("live-detail-closed");

        setSizeFull();
        var header = PageHeader.create(lastRefresh, refresh);
        setFlexShrink(0, header);
        add(header, layout);
        setFlexGrow(1, layout);

        // The map, table and open trip follow the marker stream subscription set up on attach (see
        // onAttach); the table keeps its cached total and recounts only on an explicit refresh.
    }

    /// Reloads the table, the markers and the open trip; shared by both refresh buttons.
    private void refreshAll() {
        // An explicit refresh counts again; the poll's table.refresh() keeps the cached total.
        table.reload();
        mapPanel.refresh(true);
        getUI().ifPresent(ui -> loadTripDetail(ui, false));
        lastRefresh.markRefreshed();
    }

    /// Opens the selected trip in the detail pane and loads its stop timeline and map path.
    ///
    /// The rows stay a flat table; the pane is what replaces the former tree expansion, and it
    /// keeps the map and the other trips visible while it is open.
    private void openTrip(TripRow trip) {
        // A table row wins over a map lookup that is still on the way.
        detailModel.beginLookup();
        showTrip(trip);
    }

    /// Opens a trip selected from a map popup.
    ///
    /// The popup only carries the update id, so the pane opens at once with its loading state
    /// while the full row is fetched; a lookup superseded by another selection is discarded.
    void openTripFromMap(long tripUpdateId) {
        var request = detailModel.beginLookup();
        // The header needs the full row, but the id is enough to open the pane immediately.
        var provisional = TripRow.stub(tripUpdateId);
        showLoading(provisional);

        getUI().ifPresent(ui -> CompletableFuture.runAsync(
                () -> {
                    TripRow trip;
                    try {
                        trip = client.tripRow(tripUpdateId);
                    } catch (DataAccessException e) {
                        ui.access(() -> {
                            if (detailModel.acceptsLookup(request) && isAttached()) {
                                detail.showError(provisional, message(e));
                            }
                        });
                        return;
                    }
                    ui.access(() -> {
                        if (detailModel.acceptsLookup(request) && isAttached()) {
                            showTrip(trip);
                        }
                    });
                },
                BackgroundLoads.executor()));
    }

    void showTrip(TripRow trip) {
        showLoading(trip);
        getUI().ifPresent(ui -> loadTripDetail(ui, false));
    }

    /// Puts the pane in place and shows its loading state, before any data is fetched.
    private void showLoading(TripRow trip) {
        detailModel.show(trip);
        placeDetailPane();
        detail.showLoading(trip);
        table.setActiveTrip(trip);
    }

    /// Puts the detail pane in the container that fits the viewport: the modal dialog on a narrow
    /// screen, the draggable split pane on a wide one. Runs when a trip opens and when the window
    /// crosses {@link #NARROW_VIEWPORT_PX} while a trip is open.
    private void placeDetailPane() {
        if (mobile) {
            if (layout.getSecondaryComponent() == detail) {
                layout.remove(detail);
                layout.addClassName("live-detail-closed");
            }
            if (!detailDialog.isOpened()) {
                if (detail.getParent().isEmpty()) {
                    detailDialog.add(detail);
                }
                detailDialog.open();
            }
        } else {
            if (detailDialog.isOpened()) {
                closeDialogQuietly();
            }
            if (detail.getParent().filter(detailDialog::equals).isPresent()) {
                detailDialog.remove(detail);
            }
            if (layout.getSecondaryComponent() == null) {
                layout.removeClassName("live-detail-closed");
                layout.addToSecondary(detail);
                layout.setSplitterPosition(detailSplitPosition);
            }
        }
    }

    /// Closes the dialog without its close event being read as the user closing the pane.
    private void closeDialogQuietly() {
        movingDetailPane = true;
        try {
            detailDialog.close();
        } finally {
            movingDetailPane = false;
        }
    }

    /// Closes the detail pane and cancels any stop times still on the way.
    private void closeTrip() {
        detailModel.close();
        table.setActiveTrip(null);
        if (mobile) {
            closeDialogQuietly();
        } else if (layout.getSecondaryComponent() == detail) {
            var position = layout.getSplitterPosition();
            if (position != null) {
                // Keep the width the user dragged the pane to for the next trip.
                detailSplitPosition = position;
            }
            // Give the overview the full width before dropping the detail, so its stale flex basis
            // cannot leave an empty strip where the pane used to be.
            layout.setSplitterPosition(100);
            layout.remove(detail);
        }
        layout.addClassName("live-detail-closed");
    }

    /// Loads the selected trip's stop times off the UI thread.
    ///
    /// A poll reloads the timeline too, so an open trip follows the feed without the user
    /// reselecting it. Requests are numbered so a slow reply for a previously selected trip cannot
    /// overwrite the pane.
    private void loadTripDetail(UI ui, boolean showLoading) {
        var trip = detailModel.selection().orElse(null);
        if (trip == null) {
            return;
        }
        var request = detailModel.beginDetail();
        if (showLoading) {
            detail.showLoading(trip);
        }
        CompletableFuture.runAsync(
                () -> {
                    List<StopRow> stops;
                    DataAccessException failure = null;
                    try {
                        stops = client.stopTimeUpdates(trip.tripUpdateId());
                    } catch (DataAccessException e) {
                        failure = e;
                        stops = List.of();
                    }

                    var loaded = stops;
                    var error = failure;
                    ui.access(() -> {
                        if (!detailModel.acceptsDetail(request) || !isAttached()) {
                            return;
                        }
                        if (error != null) {
                            var message = message(error);
                            if (showLoading || !detailModel.showsTimeline()) {
                                detail.showError(trip, message);
                            } else if (detailModel.reportError(message)) {
                                // Keep the last good timeline on a failed poll; a notification is enough.
                                notifyDetailError(message);
                            }
                            return;
                        }
                        detailModel.timelineShown();
                        detail.showTrip(trip, loaded, Instant.now());
                    });
                },
                BackgroundLoads.executor());
    }

    /// The message to report for a failed call, named after the exception when it has none.
    private static String message(RuntimeException e) {
        return e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
    }

    /// Tells the user once that a poll's stop-time load failed; the model decides when it is news.
    private void notifyDetailError(String message) {
        Notification.show(getTranslation("grid.error.load", message), 5000, Notification.Position.BOTTOM_END);
    }

    @Override
    public String getPageTitle() {
        return getTranslation("document.title", getTranslation("page.live.title"));
    }

    @Override
    protected void onAttach(AttachEvent attachEvent) {
        super.onAttach(attachEvent);
        var ui = attachEvent.getUI();
        // The marker feed is server-streaming: each refreshed snapshot refreshes the table, pushes
        // the map payload and reloads the open trip, and Vaadin's server push delivers the result to
        // the browser without a client poll. The initial load covers the time until the stream's
        // first snapshot arrives (cold start or a reconnect).
        markerSubscription = client.watchTripMarkers(snapshot -> onMarkers(ui, snapshot));
        mapPanel.refresh(false);
        transportOverlayUrl
                .filter(url -> !url.isBlank())
                .ifPresent(url -> mapPanel.setTransportOverlay(url, transportOverlayOpacity));
        // The pane's container depends on the viewport width: below NARROW_VIEWPORT_PX it opens as
        // a dialog overlay. The initial width comes with the extended client details; resizes are
        // pushed by the browser, and a crossing while a trip is open moves the pane across.
        var page = ui.getPage();
        var clientDetails = page.getExtendedClientDetails();
        if (clientDetails.getBodyClientWidth() != -1) {
            // Collected at UI initialization, so the width is already known: no roundtrip.
            mobile = clientDetails.getBodyClientWidth() <= NARROW_VIEWPORT_PX;
        } else {
            // A placeholder (-1) means the browser has not reported its size yet.
            clientDetails.refresh(
                    details -> ui.access(() -> mobile = details.getBodyClientWidth() <= NARROW_VIEWPORT_PX));
        }
        resizeRegistration = page.addBrowserWindowResizeListener(event -> {
            var narrow = event.getWidth() <= NARROW_VIEWPORT_PX;
            if (narrow != mobile) {
                mobile = narrow;
                if (detailModel.selection().isPresent()) {
                    placeDetailPane();
                }
            }
        });
    }

    /// Applies a pushed marker snapshot to the live view on its UI thread.
    ///
    /// Runs on the marker-stream thread when the API refreshes the snapshot; a closed session or a
    /// detached view is ignored.
    private void onMarkers(UI ui, MarkerSnapshot snapshot) {
        ui.access(() -> {
            if (!isAttached()) {
                return;
            }
            table.refresh();
            mapPanel.show(snapshot);
            loadTripDetail(ui, false);
            lastRefresh.markRefreshed();
        });
    }

    @Override
    protected void onDetach(DetachEvent detachEvent) {
        if (markerSubscription != null) {
            try {
                markerSubscription.close();
            } catch (Exception ignored) {
                // Closing only unregisters this view's listener.
            }
            markerSubscription = null;
        }
        if (resizeRegistration != null) {
            resizeRegistration.remove();
            resizeRegistration = null;
        }
        super.onDetach(detachEvent);
    }
}
