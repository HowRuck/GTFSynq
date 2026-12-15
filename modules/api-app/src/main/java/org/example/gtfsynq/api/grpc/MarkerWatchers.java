package org.example.gtfsynq.api.grpc;

import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;
import lombok.extern.slf4j.Slf4j;
import org.example.gtfsynq.shared.protocol.query.TripMarkersReply;
import org.jspecify.annotations.Nullable;

/// Tracks the streaming clients waiting for marker snapshots and fans each refresh out to them.
///
/// Subscribing delivers the current snapshot before returning, so a new stream paints the map at
/// once. A watcher that throws while receiving a snapshot is removed: its stream is gone.
@Slf4j
final class MarkerWatchers {

    private final CopyOnWriteArrayList<Consumer<TripMarkersReply>> watchers = new CopyOnWriteArrayList<>();

    /// Registers a watcher and delivers the current snapshot to it.
    ///
    /// @param initial the snapshot to deliver immediately, or null when none exists yet
    /// @param watcher receives the initial and every refreshed snapshot
    /// @return a handle that removes the watcher when closed
    AutoCloseable watch(@Nullable TripMarkersReply initial, Consumer<TripMarkersReply> watcher) {
        synchronized (this) {
            watchers.add(watcher);
            if (initial != null && !deliver(watcher, initial)) {
                watchers.remove(watcher);
            }
        }
        return () -> watchers.remove(watcher);
    }

    /// Pushes a refreshed snapshot to every watcher, dropping any whose stream failed.
    void publish(TripMarkersReply reply) {
        synchronized (this) {
            for (var watcher : watchers) {
                if (!deliver(watcher, reply)) {
                    watchers.remove(watcher);
                }
            }
        }
    }

    private static boolean deliver(Consumer<TripMarkersReply> watcher, TripMarkersReply reply) {
        try {
            watcher.accept(reply);
            return true;
        } catch (RuntimeException e) {
            log.debug("Dropping a failed marker snapshot watcher", e);
            return false;
        }
    }
}
