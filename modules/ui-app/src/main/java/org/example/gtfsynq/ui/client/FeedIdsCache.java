package org.example.gtfsynq.ui.client;

import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.function.LongSupplier;
import java.util.function.Supplier;
import org.jspecify.annotations.Nullable;

/// The feed id list, cached for a short while.
///
/// Every table view asks for the feed ids when it is built, so without a cache each navigation
/// costs one backend round trip for a list that changes only when feeds are added or removed —
/// an operational event, not a runtime one; the console has no feed management. The cache answers
/// from memory while the list is fresh and reloads once the TTL has expired, so a feed added
/// mid-TTL shows up on the next reload.
///
/// The loader runs on the caller's thread — the filter combo boxes already load on a background
/// thread — so the cache only has to be thread-safe, not asynchronous. Concurrent misses may
/// duplicate one query and the last answer wins; a failed load is not cached, so the next call
/// retries it.
final class FeedIdsCache {

    /// How long a loaded list is reused before the backend is asked again.
    static final long TTL_NANOS = TimeUnit.MINUTES.toNanos(5);

    private final Supplier<List<String>> loader;
    private final LongSupplier nanoTime;

    private volatile @Nullable List<String> ids;
    private volatile long loadedAt;

    FeedIdsCache(Supplier<List<String>> loader) {
        this(loader, System::nanoTime);
    }

    /// @param nanoTime the time source; a test pins it to control when the TTL expires
    FeedIdsCache(Supplier<List<String>> loader, LongSupplier nanoTime) {
        this.loader = loader;
        this.nanoTime = nanoTime;
    }

    /// The feed ids: the cached list while it is fresh, otherwise a fresh load from the backend.
    List<String> get() {
        var cached = ids;
        if (cached != null && nanoTime.getAsLong() - loadedAt < TTL_NANOS) {
            return cached;
        }
        var loaded = List.copyOf(loader.get());
        ids = loaded;
        loadedAt = nanoTime.getAsLong();
        return loaded;
    }
}
