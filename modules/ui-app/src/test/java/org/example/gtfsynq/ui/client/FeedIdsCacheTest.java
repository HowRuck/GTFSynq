package org.example.gtfsynq.ui.client;

import static org.assertj.core.api.Assertions.*;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Supplier;
import org.example.gtfsynq.ui.data.DataAccessException;
import org.junit.jupiter.api.Test;

/// The feed id cache: a fresh list is served from memory, an expired one is reloaded, a failure
/// is not cached, and the cached list is a copy the loader cannot mutate behind its back.
class FeedIdsCacheTest {

    private final AtomicLong now = new AtomicLong();
    private final FakeLoader loader = new FakeLoader();
    private final FeedIdsCache cache = new FeedIdsCache(loader, now::get);

    @Test
    void servesTheLoadedListFromMemoryWhileItIsFresh() {
        assertThat(cache.get()).containsExactly("a", "b");
        assertThat(cache.get()).containsExactly("a", "b");

        assertThat(loader.calls).as("a fresh list costs no backend round trip").isEqualTo(1);
    }

    @Test
    void reloadsOnceTheTtlHasExpired() {
        cache.get();
        loader.mutable.add("c");
        now.addAndGet(FeedIdsCache.TTL_NANOS + 1);

        assertThat(cache.get()).containsExactly("a", "b", "c");
        assertThat(loader.calls).isEqualTo(2);
    }

    @Test
    void doesNotCacheAFailure() {
        loader.failing = true;
        assertThatThrownBy(cache::get).isInstanceOf(DataAccessException.class);

        loader.failing = false;

        assertThat(cache.get()).as("the next call retries the load").containsExactly("a", "b");
        assertThat(loader.calls).isEqualTo(2);
    }

    @Test
    void cachesACopyTheLoaderCannotMutateLater() {
        var loaded = cache.get();
        loader.mutable.add("mutated");

        assertThat(cache.get()).as("the cached list belongs to the cache").containsExactly("a", "b");
        assertThat(loaded).containsExactly("a", "b");
    }

    /// A backend whose answer the test changes by mutating {@link #mutable} between calls.
    private static final class FakeLoader implements Supplier<List<String>> {
        private final List<String> mutable = new ArrayList<>(List.of("a", "b"));
        private int calls;
        private boolean failing;

        @Override
        public List<String> get() {
            calls++;
            if (failing) {
                throw new DataAccessException("broken", null);
            }
            return mutable;
        }
    }
}
