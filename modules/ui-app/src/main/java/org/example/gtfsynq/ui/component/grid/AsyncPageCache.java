package org.example.gtfsynq.ui.component.grid;

import com.vaadin.flow.component.UI;
import com.vaadin.flow.component.UIDetachedException;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executor;
import java.util.concurrent.atomic.AtomicLong;

/// A page cache that keeps the backend off the session-lock thread.
///
/// Vaadin runs a data provider's fetch on the request thread while it holds the session lock, so
/// a blocking backend call there stalls the whole session: the push handshake, the user's other
/// tabs and every poll wait for it. This cache answers a fetch from memory and runs the backend
/// call on the given executor instead. When a load lands, the settled callback runs on the UI
/// thread through {@code UI.access} — server push is enabled, so the owner refreshes the data
/// provider there and the new rows reach the browser without a client request.
///
/// The rules the grids rely on:
///
/// - a miss schedules one load; a second miss while it runs is skipped, so a fast scroll cannot
///   stack duplicate queries
/// - a dirty entry is served stale while its reload runs, so a poll never blanks the grid
/// - a failed key is not retried until {@link #markDirty()} or {@link #invalidate()}, so a broken
///   backend cannot spin a fetch-refresh loop
/// - a load that lands after {@link #invalidate()} is dropped, so a slow answer for an old filter
///   never lands under a new one
final class AsyncPageCache<K, V> {

    /// The backend call behind one key. It runs on the executor, never on a request thread, so it
    /// must not touch components or translations.
    @FunctionalInterface
    interface Loader<K, V> {
        V load(K key);
    }

    /// Runs on the UI thread after a load lands. {@code value} is null when the load failed and
    /// {@code failure} is null when it succeeded.
    @FunctionalInterface
    interface Settled<K, V> {
        void onSettled(K key, V value, RuntimeException failure);
    }

    /// Bounds the heap a long scroll session can pin; a full cache is dropped wholesale.
    private static final int MAX_ENTRIES = 256;

    private final Loader<K, V> loader;
    private final Executor executor;
    private final Settled<K, V> settled;

    private final Map<K, V> cache = new ConcurrentHashMap<>();
    private final Set<K> inFlight = ConcurrentHashMap.newKeySet();
    private final Set<K> dirty = ConcurrentHashMap.newKeySet();
    private final Set<K> failed = ConcurrentHashMap.newKeySet();
    private final AtomicLong epoch = new AtomicLong();

    AsyncPageCache(Loader<K, V> loader, Executor executor, Settled<K, V> settled) {
        this.loader = loader;
        this.executor = executor;
        this.settled = settled;
    }

    /// The cached value, or null on a miss. A miss schedules a load; a dirty entry is served
    /// stale while its reload runs; a failed key answers null, or its stale value, without
    /// scheduling anything.
    V get(K key) {
        var value = cache.get(key);
        if (value == null) {
            startLoad(key);
            return null;
        }
        if (dirty.contains(key)) {
            startLoad(key);
        }
        return value;
    }

    /// Starts a fresh load of a cached key, for an owner that knows the value is stale (the live
    /// table's expired count, for example). A failed or already loading key is left alone.
    void reload(K key) {
        startLoad(key);
    }

    /// Serves every cached entry stale and retries failed keys, so a poll reloads in the
    /// background without blanking the grid.
    void markDirty() {
        retryFailed();
        dirty.addAll(cache.keySet());
    }

    /// Lets a failed key be retried without marking cached entries stale.
    void retryFailed() {
        failed.clear();
    }

    /// Drops every entry. A load that lands afterwards is discarded: its epoch is stale. The
    /// in-flight markers are cleared too, so a key whose old load still runs can be scheduled
    /// again; the epoch guard is what drops the old answer.
    void invalidate() {
        epoch.incrementAndGet();
        cache.clear();
        dirty.clear();
        failed.clear();
        inFlight.clear();
    }

    /// Whether any load is currently running. {@link #invalidate()} clears this even while a load
    /// still runs, because the epoch guard drops that load's answer.
    boolean isLoading() {
        return !inFlight.isEmpty();
    }

    private void startLoad(K key) {
        if (failed.contains(key) || !inFlight.add(key)) {
            return;
        }
        var startedInEpoch = epoch.get();
        // The fetch runs on a request or access thread, where the UI is current; a test or a
        // detached session has none, and then the landed value simply waits in the cache for the
        // next request to read it.
        var ui = UI.getCurrent();
        executor.execute(() -> load(key, startedInEpoch, ui));
    }

    private void load(K key, long startedInEpoch, UI ui) {
        V loaded = null;
        RuntimeException failure = null;
        try {
            loaded = loader.load(key);
        } catch (RuntimeException e) {
            failure = e;
        }
        inFlight.remove(key);
        if (startedInEpoch != epoch.get()) {
            return;
        }
        if (failure == null) {
            if (cache.size() >= MAX_ENTRIES) {
                cache.clear();
            }
            cache.put(key, loaded);
            failed.remove(key);
        } else {
            failed.add(key);
        }
        dirty.remove(key);
        var value = loaded;
        var error = failure;
        if (ui != null) {
            try {
                ui.access(() -> settled.onSettled(key, value, error));
            } catch (UIDetachedException ignored) {
                // The session ended while the load ran; the cached value serves the next request.
            }
        }
    }
}
