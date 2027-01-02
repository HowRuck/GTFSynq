package org.example.gtfsynq.ui.component.live;

import com.vaadin.flow.component.UI;
import com.vaadin.flow.component.button.Button;
import com.vaadin.flow.component.button.ButtonVariant;
import com.vaadin.flow.component.card.Card;
import com.vaadin.flow.component.html.Div;
import com.vaadin.flow.component.notification.Notification;
import com.vaadin.flow.component.progressbar.ProgressBar;
import com.vaadin.flow.function.SerializableConsumer;
import com.vaadin.flow.signals.Signal;
import io.github.dr0idbot.vlucide.LucideIcon;
import java.util.LinkedHashMap;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;
import org.example.gtfsynq.ui.component.grid.Filters;
import org.example.gtfsynq.ui.data.MarkerSnapshot;
import org.example.gtfsynq.ui.data.MarkerSource;
import org.example.gtfsynq.ui.format.MarkerRules;
import org.example.gtfsynq.ui.support.BackgroundLoads;
import org.example.gtfsynq.ui.support.PayloadCodec;
import org.example.gtfsynq.ui.viewmodel.LiveViewModel;
import org.example.gtfsynq.ui.viewmodel.MapLock;

/// The map and the lock overlay that covers it: where the live trips are, and whether that picture
/// can be trusted.
///
/// One component because the two are one thing — the overlay exists to cover this map while its
/// markers load, fail or age out — and both follow the same {@link LiveViewModel}. The panel owns
/// the marker query through {@link MarkerSource}, so a view adds the panel and asks it to refresh,
/// and a test renders it against a fixed snapshot with no backend.
///
/// The panel never polls: a view decides when to refresh or pushes a snapshot it received from
/// the marker stream, because the same event usually refreshes more than the map.
public class LiveMapPanel extends Div {

    private final MarkerSource source;
    private final LiveViewModel viewModel = new LiveViewModel();
    private final LiveMap map = new LiveMap();
    private final Card lockCard = new Card();
    private final Div lockOverlay = new Div(lockCard);
    private final Executor loads;

    /// Builds the panel on the console's shared executor.
    ///
    /// @param source the marker query
    /// @param openTrip receives the update id a popup's "open trip" action carries
    /// @param refreshAll what the lock card's own refresh button runs, usually the whole view's
    ///     refresh, so a locked map can be retried without leaving the page
    public LiveMapPanel(MarkerSource source, SerializableConsumer<Long> openTrip, Runnable refreshAll) {
        this(source, openTrip, refreshAll, BackgroundLoads.executor());
    }

    LiveMapPanel(MarkerSource source, SerializableConsumer<Long> openTrip, Runnable refreshAll, Executor loads) {
        this.source = source;
        this.loads = loads;

        // The overlay is a sibling of the map, so the map keeps ownership of its canvas and the
        // card uses regular Vaadin components and theme colours.
        getStyle().set("position", "relative").set("width", "100%").set("height", "100%");
        setMinHeight("16rem");

        map.getElement().setAttribute("aria-label", getTranslation("live.map.aria"));
        map.setReachedTexts(getTranslation("live.map.reached.justNow"), getTranslation("live.map.reached.minutes"));
        map.setOpenTripText(getTranslation("live.map.openTrip"));
        map.addTripOpenListener(openTrip);
        // The panel takes the height the split gives it, and the map fills the panel.
        map.getElement().getStyle().set("height", "100%");

        // One blurred, interaction-blocking screen covers the map whenever it has no trustworthy
        // markers: while they load, when they could not be fetched, and once they have aged out.
        // Its content follows the lock state the ViewModel derives (see applyLock).
        var lockIcon = LucideIcon.CLOCK.create();
        lockCard.setHeaderPrefix(lockIcon);
        var lockProgress = new ProgressBar();
        lockProgress.setIndeterminate(true);
        lockCard.add(lockProgress);
        var lockRefresh =
                new Button(getTranslation("live.refresh"), LucideIcon.REFRESH_CW.create(), event -> refreshAll.run());
        lockRefresh.addThemeVariants(ButtonVariant.PRIMARY);
        lockCard.addToFooter(lockRefresh);
        lockCard.addClassName("live-map-lock-card");
        lockCard.setAriaRole("alert");

        lockOverlay.addClassName("live-map-lock");
        lockOverlay.setVisible(false);

        // The lock follows the ViewModel once: the overlay and the card's controls bind, and the
        // two parts with no bind method (the card text and the map's inert attribute) follow in an
        // effect owned by this panel, so it ends when the panel is detached.
        lockOverlay.bindVisible(viewModel.locked());
        lockProgress.bindVisible(viewModel.progressVisible());
        lockRefresh.bindVisible(viewModel.refreshVisible());
        lockIcon.bindVisible(viewModel.refreshVisible());
        Signal.effect(this, this::applyLock);

        add(map, lockOverlay);
    }

    /// Points the map at an alternative raster overlay, for example a self-hosted tile server.
    ///
    /// @param tilesUrl tile URL template, or blank to restore the built-in basemap
    /// @param opacity blend opacity, clamped to 0..1 by the element
    public void setTransportOverlay(String tilesUrl, double opacity) {
        map.setTransportOverlay(tilesUrl, opacity);
    }

    /// Loads the markers again.
    ///
    /// A load that arrives while another is in flight is dropped by the ViewModel instead of
    /// stacking, and a snapshot whose content did not change is not pushed to the element.
    ///
    /// @param showProgress whether the lock card may show its spinner even though markers are on
    ///     screen; a manual refresh asks for it, a poll does not
    public void refresh(boolean showProgress) {
        // Before attach there is no session to push a payload to, so a refresh has nowhere to go.
        getUI().ifPresent(ui -> load(ui, showProgress, source::tripMarkers));
    }

    /// Shows a snapshot pushed by the marker stream, without querying the backend again.
    ///
    /// Called on the UI thread from the view's marker subscription; the fingerprint and JSON
    /// build still run off the UI thread, on the same path as a polled refresh.
    ///
    /// @param snapshot the snapshot from the server stream
    public void show(MarkerSnapshot snapshot) {
        getUI().ifPresent(ui -> load(ui, false, () -> snapshot));
    }

    /// Loads every marker off the UI thread.
    ///
    /// The map has its own query rather than following a table: the table shows one page at a
    /// time, but the map is an overview of every live trip.
    ///
    /// A load is bounded twice: by the client deadline on the gRPC call, and by a watchdog that
    /// reports a call that never reports back (a queued UI access, a lost worker). The ViewModel
    /// owns the state of the load; this method only fetches, builds the payload and pushes it to
    /// the map.
    private void load(UI ui, boolean showProgress, Supplier<MarkerSnapshot> fetch) {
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
                            MarkerSnapshot snapshot;
                            try {
                                snapshot = fetch.get();
                            } catch (RuntimeException e) {
                                var failure = message(e);
                                ui.access(() -> viewModel.failed(token, failure).ifPresent(this::showError));
                                return;
                            }

                            // At tens of thousands of trips the payload is megabytes; building it
                            // here keeps the UI thread free, and an unchanged snapshot skips it.
                            // The JSON is gzip + base64 encoded here too, off the UI thread, so
                            // the SSE push carries ~60-75% fewer bytes and the session stores the
                            // smaller compressed form.
                            var fingerprint = MarkerRules.fingerprint(snapshot.trips());
                            var json = viewModel.sameAsShown(fingerprint)
                                    ? null
                                    : PayloadCodec.encode(
                                            LiveMap.json(MarkerPresentation.markers(snapshot.trips(), texts)));
                            // Record the load and push its payload together on the UI thread, so
                            // the ViewModel cannot leave Loading (and accept an overlapping load)
                            // before this payload has reached the map in order.
                            try {
                                ui.access(() -> viewModel
                                        .loaded(token, fingerprint, json, snapshot.computedAt())
                                        .ifPresent(payload -> {
                                            if (isAttached()) {
                                                map.setMarkersJson(payload);
                                            }
                                        }));
                            } catch (RuntimeException e) {
                                // The session is gone; the load's state no longer matters.
                            }
                        },
                        loads)
                .orTimeout(source.markerDeadlineSeconds() + 5, TimeUnit.SECONDS)
                .whenComplete((ignored, failure) -> {
                    if (failure == null) {
                        return;
                    }
                    try {
                        // The deadline text needs the UI thread, so the message is resolved there.
                        ui.access(() -> viewModel
                                .failed(token, getTranslation("error.api.deadline", source.markerDeadlineSeconds()))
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
        // The loading state speaks with the shared loading indicator's quiet label (see
        // styles.css), so the map's and the grid's loading screens on the live view match; the
        // other states keep the Card title typography.
        lockCard.getElement().getClassList().set("loading", lock instanceof MapLock.Loading);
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

    /// The map itself, for a test that asserts what the panel pushed to it.
    LiveMap map() {
        return map;
    }

    /// The overlay that covers the map, for a test that asserts the lock follows the load.
    Div lockOverlay() {
        return lockOverlay;
    }
}
