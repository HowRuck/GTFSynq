package org.example.gtfsynq.ui.viewmodel;

import java.time.Instant;
import org.example.gtfsynq.ui.format.MarkerRules;
import org.jspecify.annotations.Nullable;

/// The live map's lock state, decided from the marker snapshot and the in-flight load.
///
/// The map is locked whenever a marker on screen could not be trusted: while the first snapshot
/// loads, once the snapshot has aged past {@link MarkerRules#MAX_MARKER_AGE}, or when a load failed
/// and nothing was ever shown. A poll that merely refreshes fresh markers leaves the map open, so a
/// routine refresh does not flicker a lock over a good map.
public sealed interface MapLock {

    /// The map is usable: markers are on screen and not too old.
    record Open() implements MapLock {}

    /// The first snapshot is on its way, or the user asked for a refresh.
    record Loading() implements MapLock {}

    /// The markers on screen are older than {@code minutes}, so they are shown but cannot be used.
    record Stale(int minutes) implements MapLock {}

    /// No snapshot has ever loaded, and none is in flight.
    record Unavailable() implements MapLock {}

    /// The lock for the given state. Loading wins, then staleness, then a map that never loaded.
    ///
    /// The caller sets {@code showLoading} whenever the snapshot is missing, so a silent load can
    /// never leave the map open with no markers on it.
    ///
    /// @param showLoading whether the current load may show its progress, rather than stay silent
    /// @param loading whether a marker load is in flight
    /// @param computedAt when the markers on screen were computed, or null before the first snapshot
    /// @param loaded whether any snapshot has been shown
    /// @param now the instant the lock is decided at
    static MapLock of(boolean showLoading, boolean loading, @Nullable Instant computedAt, boolean loaded, Instant now) {
        if (showLoading && loading) {
            return new Loading();
        }
        if (MarkerRules.isStale(computedAt, now)) {
            return new Stale((int) MarkerRules.MAX_MARKER_AGE.toMinutes());
        }
        if (!loaded && !loading) {
            return new Unavailable();
        }
        return new Open();
    }

    /// Whether the overlay covers the map and takes it out of pointer and keyboard interaction.
    default boolean locked() {
        return !(this instanceof Open);
    }
}
