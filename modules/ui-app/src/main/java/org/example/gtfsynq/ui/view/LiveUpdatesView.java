package org.example.gtfsynq.ui.view;

import com.vaadin.flow.component.AttachEvent;
import com.vaadin.flow.component.DetachEvent;
import com.vaadin.flow.component.Key;
import com.vaadin.flow.component.Shortcuts;
import com.vaadin.flow.component.UI;
import com.vaadin.flow.component.button.Button;
import com.vaadin.flow.component.button.ButtonVariant;
import com.vaadin.flow.component.card.Card;
import com.vaadin.flow.component.dialog.Dialog;
import com.vaadin.flow.component.html.Div;
import com.vaadin.flow.component.icon.Icon;
import com.vaadin.flow.component.icon.VaadinIcon;
import com.vaadin.flow.component.notification.Notification;
import com.vaadin.flow.component.orderedlayout.VerticalLayout;
import com.vaadin.flow.component.progressbar.ProgressBar;
import com.vaadin.flow.component.splitlayout.SplitLayout;
import com.vaadin.flow.data.provider.SortDirection;
import com.vaadin.flow.router.HasDynamicTitle;
import com.vaadin.flow.router.Route;
import com.vaadin.flow.shared.Registration;
import com.vaadin.flow.signals.Signal;
import jakarta.inject.Inject;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.eclipse.microprofile.config.inject.ConfigProperty;
import org.example.gtfsynq.shared.protocol.query.StopTimeUpdate;
import org.example.gtfsynq.shared.protocol.query.TripMarker;
import org.example.gtfsynq.shared.protocol.query.TripUpdate;
import org.example.gtfsynq.ui.MainLayout;
import org.example.gtfsynq.ui.client.DataAccessException;
import org.example.gtfsynq.ui.client.GtfsQueryClient;
import org.example.gtfsynq.ui.component.PageHeader;
import org.example.gtfsynq.ui.component.grid.Filters;
import org.example.gtfsynq.ui.component.grid.LiveUpdatesGrid;
import org.example.gtfsynq.ui.component.live.LiveMap;
import org.example.gtfsynq.ui.component.live.MarkerPresentation;
import org.example.gtfsynq.ui.component.live.TripDetailPanel;
import org.example.gtfsynq.ui.format.MarkerRules;
import org.example.gtfsynq.ui.viewmodel.LiveViewModel;
import org.example.gtfsynq.ui.viewmodel.MapLock;

/// Live trip updates, refreshed while the view is attached.
@Route(value = "live", layout = MainLayout.class)
public class LiveUpdatesView extends VerticalLayout implements HasDynamicTitle {

    private static final int POLL_INTERVAL_MS = 60_000;

    /// Viewports up to this width get the detail pane as a dialog overlay instead of a split pane.
    static final int NARROW_VIEWPORT_PX = 640;

    /// Runs the blocking backend loads. One virtual thread per load keeps a slow query from starving
    /// the others - and the other sessions - which the common ForkJoinPool does once a few
    /// multi-second gRPC calls are in flight.
    private static final ExecutorService BACKGROUND_LOADS = Executors.newVirtualThreadPerTaskExecutor();

    private final GtfsQueryClient client;
    private final LiveViewModel viewModel = new LiveViewModel();
    private final LiveUpdatesGrid table;
    private final LiveMap map = new LiveMap();
    private final SplitLayout layout = new SplitLayout(SplitLayout.Orientation.HORIZONTAL);
    private final TripDetailPanel detail = new TripDetailPanel();
    final Dialog detailDialog = new Dialog();
    // Whether the viewport is narrow enough for the dialog overlay; set from the client details.
    boolean mobile;
    // Set while the pane is moved between the dialog and the split, so the dialog's close event
    // is not mistaken for the user closing the pane.
    private boolean movingDetailPane;
    private final Div lockOverlay;
    private final Card lockCard;
    private final Icon lockIcon;
    private final ProgressBar lockProgress;
    private final Button lockRefresh;

    // Optional is the MicroProfile Config way to read a property that may be absent: an empty
    // value in application.yaml counts as absent for a plain String injection.
    @SuppressWarnings("OptionalUsedAsFieldOrParameterType")
    @ConfigProperty(name = "gtfsynq.ui.map.transport-overlay-url")
    Optional<String> transportOverlayUrl;

    @ConfigProperty(name = "gtfsynq.ui.map.transport-overlay-opacity", defaultValue = "0.55")
    double transportOverlayOpacity;

    private Registration pollRegistration;
    private Registration resizeRegistration;
    private boolean attached;
    private TripUpdate selectedTrip;
    private long tripLookupRequest;
    private long detailRequest;
    private boolean detailLoaded;
    private String lastDetailError;
    private double detailSplitPosition = 70;

    @Inject
    public LiveUpdatesView(GtfsQueryClient client) {
        this.client = client;
        table = new LiveUpdatesGrid(client, "lastSeenAt", SortDirection.DESCENDING);

        // Feed, agency, route and route type are inline header filters inside the grid.
        var refresh = new Button(getTranslation("live.refresh"), event -> refreshAll());
        refresh.setIcon(VaadinIcon.REFRESH.create());

        map.getElement().setAttribute("aria-label", getTranslation("live.map.aria"));
        map.setReachedTexts(getTranslation("live.map.reached.justNow"), getTranslation("live.map.reached.minutes"));
        map.setOpenTripText(getTranslation("live.map.openTrip"));
        map.addTripOpenListener(this::openTripFromMap);

        // One blurred, interaction-blocking screen covers the map whenever it has no trustworthy
        // markers: while they load, when they could not be fetched, and once they have aged out.
        // Its content follows the lock state the ViewModel derives (see {@link #applyLock}).
        lockCard = new Card();
        lockIcon = VaadinIcon.CLOCK.create();
        lockCard.setHeaderPrefix(lockIcon);
        lockProgress = new ProgressBar();
        lockProgress.setIndeterminate(true);
        lockCard.add(lockProgress);
        lockRefresh = new Button(getTranslation("live.refresh"), VaadinIcon.REFRESH.create(), event -> refreshAll());
        lockRefresh.addThemeVariants(ButtonVariant.PRIMARY);
        lockCard.addToFooter(lockRefresh);
        lockCard.addClassName("live-map-lock-card");
        lockCard.getElement().setAttribute("role", "alert");

        lockOverlay = new Div(lockCard);
        lockOverlay.addClassName("live-map-lock");
        lockOverlay.setVisible(false);

        // The lock follows the ViewModel once: the overlay and the card's controls bind, and the
        // two parts with no bind method (the card text and the map's inert attribute) follow in an
        // effect owned by this view, so it ends when the view is detached.
        lockOverlay.bindVisible(viewModel.locked());
        lockProgress.bindVisible(viewModel.progressVisible());
        lockRefresh.bindVisible(viewModel.refreshVisible());
        lockIcon.bindVisible(viewModel.refreshVisible());
        Signal.effect(this, this::applyLock);

        // The overlay is a sibling of the map, so the map keeps ownership of its canvas and the
        // card uses regular Vaadin components and theme colours.
        var mapArea = new Div(map, lockOverlay);
        mapArea.getStyle().set("position", "relative").set("width", "100%").set("height", "100%");
        mapArea.setMinHeight("16rem");

        // The component's default height keeps it usable on its own; the split panel decides the
        // height here, and the map resizes with the splitter.
        map.getElement().getStyle().set("height", "100%");

        table.setSizeFull();
        table.setMinHeight("12rem");
        table.addItemClickListener(event -> openTrip(event.getItem()));
        table.setOpenTripHandler(this::openTrip);

        detail.addCloseListener(event -> closeTrip());
        // On a narrow viewport the pane opens in a modal dialog instead of the split, so the map
        // and table keep the full width; the dialog supplies the overlay, ESC handling and focus.
        detailDialog.setCloseOnOutsideClick(false);
        detailDialog.setWidth("100%");
        detailDialog.setHeight("100%");
        detailDialog.addOpenedChangeListener(event -> {
            if (!event.isOpened() && event.isFromClient() && !movingDetailPane && selectedTrip != null) {
                closeTrip();
            }
        });
        Shortcuts.addShortcutListener(
                this,
                event -> {
                    if (selectedTrip != null) {
                        closeTrip();
                    }
                },
                Key.ESCAPE);

        var split = new SplitLayout(mapArea, table);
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
        var header = PageHeader.create(refresh);
        setFlexShrink(0, header);
        add(header, layout);
        setFlexGrow(1, layout);
    }

    /// Reloads the table, the markers and the open trip; shared by both refresh buttons.
    private void refreshAll() {
        // An explicit refresh counts again; the poll's table.refresh() keeps the cached total.
        table.reload();
        getUI().ifPresent(ui -> {
            loadMarkers(ui, true);
            loadTripDetail(ui, false);
        });
    }

    /// Opens the selected trip in the detail pane and loads its stop timeline and map path.
    ///
    /// The rows stay a flat table; the pane is what replaces the former tree expansion, and it
    /// keeps the map and the other trips visible while it is open.
    private void openTrip(TripUpdate trip) {
        // A table row wins over a map lookup that is still on the way.
        tripLookupRequest++;
        showTrip(trip);
    }

    /// Opens a trip selected from a map popup.
    ///
    /// The popup only carries the update id, so the pane opens at once with its loading state
    /// while the full row is fetched; a lookup superseded by another selection is discarded.
    void openTripFromMap(long tripUpdateId) {
        var request = ++tripLookupRequest;
        // The header needs the full row, but the id is enough to open the pane immediately.
        var provisional = TripUpdate.newBuilder().setTripUpdateId(tripUpdateId).build();
        showLoading(provisional);

        getUI().ifPresent(ui -> CompletableFuture.runAsync(
                () -> {
                    TripUpdate trip;
                    try {
                        trip = client.tripUpdate(tripUpdateId);
                    } catch (DataAccessException e) {
                        ui.access(() -> {
                            if (request == tripLookupRequest && attached) {
                                var message =
                                        e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
                                detail.showError(provisional, message);
                            }
                        });
                        return;
                    }
                    ui.access(() -> {
                        if (request == tripLookupRequest && attached) {
                            showTrip(trip);
                        }
                    });
                },
                BACKGROUND_LOADS));
    }

    void showTrip(TripUpdate trip) {
        showLoading(trip);
        getUI().ifPresent(ui -> loadTripDetail(ui, false));
    }

    /// Puts the pane in place and shows its loading state, before any data is fetched.
    private void showLoading(TripUpdate trip) {
        selectedTrip = trip;
        detailLoaded = false;
        lastDetailError = null;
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
        selectedTrip = null;
        detailLoaded = false;
        tripLookupRequest++;
        detailRequest++;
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
        var trip = selectedTrip;
        if (trip == null) {
            return;
        }
        var request = ++detailRequest;
        if (showLoading) {
            detail.showLoading(trip);
        }
        CompletableFuture.runAsync(
                () -> {
                    List<StopTimeUpdate> stops;
                    DataAccessException failure = null;
                    try {
                        stops = client.stopTimeUpdates(trip.getTripUpdateId());
                    } catch (DataAccessException e) {
                        failure = e;
                        stops = List.of();
                    }

                    var loaded = stops;
                    var error = failure;
                    ui.access(() -> {
                        if (request != detailRequest || !attached) {
                            return;
                        }
                        if (error != null) {
                            var message = error.getMessage() == null
                                    ? error.getClass().getSimpleName()
                                    : error.getMessage();
                            if (showLoading || !detailLoaded) {
                                detail.showError(trip, message);
                            } else {
                                // Keep the last good timeline on a failed poll; a notification is enough.
                                reportDetailError(message);
                            }
                            return;
                        }
                        lastDetailError = null;
                        detailLoaded = true;
                        detail.showTrip(trip, loaded, Instant.now());
                    });
                },
                BACKGROUND_LOADS);
    }

    /// Loads every marker off the UI thread.
    ///
    /// The map has its own query rather than following the table: the table shows one page at a
    /// time, but the map is an overview of every live trip. A poll that arrives while the previous
    /// load is still running is dropped instead of stacking requests.
    ///
    /// A load is bounded twice: by the client deadline on the gRPC call, and by a watchdog that
    /// reports a call that never reports back (a queued UI access, a lost worker). The ViewModel
    /// owns the state of the load; this method only fetches, builds the payload and pushes it to the
    /// map.
    ///
    /// @param showProgress whether to show the map's loading state even after the first snapshot
    private void loadMarkers(UI ui, boolean showProgress) {
        var request = viewModel.beginLoad(showProgress);
        if (request.isEmpty()) {
            return;
        }
        var token = request.getAsLong();
        // Translations need the UI thread, so they are captured up front: the background task can
        // then fingerprint, build and serialise the whole payload without touching the UI.
        var texts = markerTexts();

        CompletableFuture.runAsync(
                        () -> {
                            List<TripMarker> markers;
                            var computedAt = Instant.now();
                            String failure = null;
                            try {
                                var reply = client.tripMarkers();
                                markers = reply.getItemsList();
                                if (reply.hasComputedAt()) {
                                    computedAt = Instant.ofEpochSecond(
                                            reply.getComputedAt().getSeconds(),
                                            reply.getComputedAt().getNanos());
                                }
                            } catch (RuntimeException e) {
                                failure = message(e);
                                markers = List.of();
                            }

                            if (failure != null) {
                                viewModel
                                        .failed(token, failure)
                                        .ifPresent(message -> ui.access(() -> showError(message)));
                                return;
                            }

                            var loadedMarkers = markers;
                            // At tens of thousands of trips the payload is megabytes; building it
                            // here keeps the UI thread free, and an unchanged snapshot skips it.
                            var fingerprint = MarkerRules.fingerprint(loadedMarkers);
                            var json = viewModel.sameAsShown(fingerprint)
                                    ? null
                                    : LiveMap.json(MarkerPresentation.markers(loadedMarkers, texts));
                            viewModel
                                    .loaded(token, fingerprint, json, computedAt)
                                    .ifPresent(payload -> ui.access(() -> {
                                        if (attached) {
                                            map.setMarkersJson(payload);
                                        }
                                    }));
                        },
                        BACKGROUND_LOADS)
                .orTimeout(client.markerDeadlineSeconds() + 5, TimeUnit.SECONDS)
                .whenComplete((ignored, failure) -> {
                    if (failure == null) {
                        return;
                    }
                    try {
                        // The deadline text needs the UI thread, so the message is resolved there.
                        ui.access(() -> viewModel
                                .failed(token, getTranslation("error.api.deadline", client.markerDeadlineSeconds()))
                                .ifPresent(this::showError));
                    } catch (RuntimeException e) {
                        // The session is gone; the load's state no longer matters.
                    }
                });
    }

    /// Applies the parts of the lock that have no bind method: the card's text, and the map's
    /// {@code inert} attribute, which takes the map out of pointer and keyboard interaction so a
    /// stale marker cannot be clicked or focused behind the blur.
    private void applyLock() {
        var lock = viewModel.mapLock().get();
        map.getElement().setAttribute("inert", lock.locked());
        switch (lock) {
            case MapLock.Open ignored -> {
                // Nothing to show: the map stays interactive.
            }
            case MapLock.Loading ignored -> setLockCard(getTranslation("live.map.loading"), "");
            case MapLock.Stale stale ->
                setLockCard(
                        getTranslation("live.map.stale.title"), getTranslation("live.map.stale.text", stale.minutes()));
            case MapLock.Unavailable ignored ->
                setLockCard(getTranslation("live.map.unavailable.title"), getTranslation("live.map.unavailable.text"));
        }
    }

    private void setLockCard(String title, String subtitle) {
        lockCard.setTitle(title);
        lockCard.setSubtitle(subtitle);
    }

    /// Captures the translated strings the marker payload needs on the UI thread, so the background
    /// load can build the payload without touching the UI.
    private MarkerPresentation.MarkerTexts markerTexts() {
        var labels = new LinkedHashMap<Integer, String>();
        for (var type : Filters.ROUTE_TYPES) {
            labels.put(type, getTranslation("filter.routeType." + type));
        }
        return new MarkerPresentation.MarkerTexts(labels, getTranslation("live.map.delay", "{0}"));
    }

    /// Shows a load failure. The ViewModel reports each distinct failure once, so polling does not
    /// repeat the same notification every interval.
    private void showError(String message) {
        Notification.show(getTranslation("grid.error.load", message), 5000, Notification.Position.BOTTOM_END);
    }

    /// The message to report for a failed call, named after the exception when it has none.
    private static String message(RuntimeException e) {
        return e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
    }

    private void reportDetailError(String message) {
        if (!message.equals(lastDetailError)) {
            lastDetailError = message;
            Notification.show(getTranslation("grid.error.load", message), 5000, Notification.Position.BOTTOM_END);
        }
    }

    @Override
    public String getPageTitle() {
        return getTranslation("document.title", getTranslation("page.live.title"));
    }

    @Override
    protected void onAttach(AttachEvent attachEvent) {
        super.onAttach(attachEvent);
        attached = true;
        var ui = attachEvent.getUI();
        transportOverlayUrl
                .filter(url -> !url.isBlank())
                .ifPresent(url -> map.setTransportOverlay(url, transportOverlayOpacity));
        ui.setPollInterval(POLL_INTERVAL_MS);
        pollRegistration = ui.addPollListener(event -> {
            table.refresh();
            loadMarkers(ui, false);
            loadTripDetail(ui, false);
        });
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
                if (selectedTrip != null) {
                    placeDetailPane();
                }
            }
        });
        loadMarkers(ui, true);
    }

    @Override
    protected void onDetach(DetachEvent detachEvent) {
        attached = false;
        if (pollRegistration != null) {
            pollRegistration.remove();
            pollRegistration = null;
        }
        if (resizeRegistration != null) {
            resizeRegistration.remove();
            resizeRegistration = null;
        }
        detachEvent.getUI().setPollInterval(-1);
        super.onDetach(detachEvent);
    }
}
