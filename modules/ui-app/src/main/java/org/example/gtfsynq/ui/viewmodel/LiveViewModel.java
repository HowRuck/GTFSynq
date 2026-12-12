package org.example.gtfsynq.ui.viewmodel;

import com.vaadin.flow.signals.Signal;
import com.vaadin.flow.signals.local.ValueSignal;
import java.time.Instant;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.concurrent.atomic.AtomicLong;
import org.jspecify.annotations.Nullable;

/// The live screen's marker state: what is on screen, whether it can be trusted, and which load is
/// allowed to finish.
///
/// The view fetches the snapshot and builds the map payload, because that needs the client and the
/// component's serialiser; the ViewModel decides what that payload means. It numbers the loads so a
/// late reply cannot replace a newer one, drops a load while another is in flight, and reports each
/// distinct failure once. Local signals are thread-safe, so a load that completes on a background
/// thread writes here without {@code UI.access()}.
public final class LiveViewModel {

    /// The marker snapshot in one value, so the phase, the payload and the error can never disagree.
    ///
    /// {@code previous} is the snapshot the map last showed: loading and failing keep it, so a failed
    /// refresh leaves the last good markers on screen instead of blanking the map.
    public sealed interface Markers {

        /// Nothing has loaded yet.
        record Empty() implements Markers {}

        /// A load is in flight. {@code progress} says whether it may show the lock card's spinner;
        /// a poll over good markers stays silent.
        record Loading(Markers previous, boolean progress) implements Markers {}

        /// The payload on screen, the content fingerprint it was built from, and when the API
        /// computed it.
        record Loaded(String json, long fingerprint, Instant computedAt) implements Markers {}

        /// The last load failed. The map keeps showing {@code previous}.
        record Failed(Markers previous, String message) implements Markers {}

        /// The payload the map is showing, through a load or a failure.
        static Optional<Loaded> payload(Markers state) {
            return switch (state) {
                case Loaded loaded -> Optional.of(loaded);
                case Loading loading -> payload(loading.previous());
                case Failed failed -> payload(failed.previous());
                case Empty empty -> Optional.empty();
            };
        }

        /// Whether any snapshot has reached the map.
        static boolean loaded(Markers state) {
            return payload(state).isPresent();
        }

        /// When the payload on screen was computed, or null before the first snapshot.
        static @Nullable Instant computedAt(Markers state) {
            return payload(state).map(Loaded::computedAt).orElse(null);
        }
    }

    private final ValueSignal<Markers> markers = new ValueSignal<>(new Markers.Empty());
    private final Signal<MapLock> mapLock = markers.map(LiveViewModel::lock);
    private final Signal<Boolean> locked = mapLock.map(MapLock::locked);
    private final Signal<Boolean> progressVisible = mapLock.map(lock -> lock instanceof MapLock.Loading);
    private final Signal<Boolean> refreshVisible =
            mapLock.map(lock -> lock instanceof MapLock.Stale || lock instanceof MapLock.Unavailable);

    private final AtomicLong latestRequest = new AtomicLong();
    private @Nullable String lastReportedError;

    /// The marker snapshot, read-only.
    public Signal<Markers> markers() {
        return markers.asReadonly();
    }

    /// The lock the map should show now. Staleness is decided when this is read, so it follows the
    /// clock without a signal write.
    public Signal<MapLock> mapLock() {
        return mapLock;
    }

    /// Whether the overlay covers the map and takes it out of interaction.
    public Signal<Boolean> locked() {
        return locked;
    }

    /// Whether the lock card shows the load's spinner, rather than a manual refresh.
    public Signal<Boolean> progressVisible() {
        return progressVisible;
    }

    /// Whether the lock card offers a manual refresh, which is every locked state but a load with
    /// progress.
    public Signal<Boolean> refreshVisible() {
        return refreshVisible;
    }

    /// Starts a load unless one is already in flight, which a poll during a slow load must not stack.
    ///
    /// Called from the UI thread only.
    ///
    /// @param showProgress whether a manual refresh or the first load asked for it
    /// @return the request token to pass back to {@link #loaded} or {@link #failed}, or empty when
    ///     the load was dropped
    public OptionalLong beginLoad(boolean showProgress) {
        var current = markers.peek();
        if (current instanceof Markers.Loading) {
            return OptionalLong.empty();
        }
        var request = latestRequest.incrementAndGet();
        markers.set(new Markers.Loading(current, showProgress || !Markers.loaded(current)));
        return OptionalLong.of(request);
    }

    /// Whether a snapshot with this fingerprint is already on screen, so the caller can skip building
    /// the multi-megabyte payload again.
    public boolean sameAsShown(long fingerprint) {
        return Markers.payload(markers.peek()).map(Markers.Loaded::fingerprint).orElse(Long.MIN_VALUE) == fingerprint;
    }

    /// Accepts a finished load.
    ///
    /// @param request the token from {@link #beginLoad}
    /// @param fingerprint content fingerprint of the snapshot
    /// @param json the payload to show, or null when it is unchanged from what is on screen
    /// @param computedAt when the API computed the snapshot
    /// @return the payload to push to the map, or empty when this load was superseded or the
    ///     payload did not change
    public Optional<String> loaded(long request, long fingerprint, @Nullable String json, Instant computedAt) {
        if (request != latestRequest.get()) {
            return Optional.empty();
        }
        var shown = Markers.payload(markers.peek());
        var payload = json != null ? json : shown.map(Markers.Loaded::json).orElse("");
        lastReportedError = null;
        markers.set(new Markers.Loaded(payload, fingerprint, computedAt));
        return Optional.ofNullable(json);
    }

    /// Accepts a failed load, or a load that never reported back. The last good markers stay on
    /// screen and the map locks only if they have aged out.
    ///
    /// @param request the token from {@link #beginLoad}
    /// @param message the failure to report
    /// @return the message to report, or empty when this load was superseded or the failure was
    ///     already reported
    public Optional<String> failed(long request, String message) {
        if (request != latestRequest.get()) {
            return Optional.empty();
        }
        var current = markers.peek();
        var base = current instanceof Markers.Loading loading ? loading.previous() : current;
        markers.set(new Markers.Failed(base, message));
        if (Objects.equals(message, lastReportedError)) {
            return Optional.empty();
        }
        lastReportedError = message;
        return Optional.of(message);
    }

    private static MapLock lock(Markers state) {
        var now = Instant.now();
        return switch (state) {
            case Markers.Empty empty -> MapLock.of(false, false, null, false, now);
            case Markers.Loading loading ->
                MapLock.of(loading.progress(), true, Markers.computedAt(loading), Markers.loaded(loading), now);
            case Markers.Loaded loaded -> MapLock.of(false, false, loaded.computedAt(), true, now);
            case Markers.Failed failed ->
                MapLock.of(false, false, Markers.computedAt(failed), Markers.loaded(failed), now);
        };
    }
}
