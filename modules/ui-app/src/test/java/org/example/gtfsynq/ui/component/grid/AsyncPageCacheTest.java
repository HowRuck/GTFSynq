package org.example.gtfsynq.ui.component.grid;

import static org.assertj.core.api.Assertions.*;

import com.vaadin.flow.component.UI;
import java.util.ArrayList;
import java.util.List;
import org.example.gtfsynq.ui.data.DataAccessException;
import org.example.gtfsynq.ui.support.TestUi;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/// The cache rules every grid relies on: one load per miss, stale-while-revalidate on a poll, no
/// retry of a failed key, and a late answer dropped after an invalidate.
class AsyncPageCacheTest {

    private final ManualExecutor executor = new ManualExecutor();
    private final FakeLoader loader = new FakeLoader();
    private final List<String> settled = new ArrayList<>();
    private final AsyncPageCache<String, String> cache = new AsyncPageCache<>(
            loader::load, executor, (key, value, failure) -> settled.add(key + "=" + value + "/" + failure));

    @BeforeEach
    void noUiCurrent() {
        // A landed load delivers through UI.access only when a UI is current; the tests that want
        // delivery say so with TestUi, the rest read the cache directly.
        UI.setCurrent(null);
    }

    @Test
    void aMissSchedulesOneLoadAndAHitServesTheCache() {
        assertThat(cache.get("a")).isNull();
        assertThat(executor.pending()).isEqualTo(1);

        assertThat(cache.get("a"))
                .as("a second miss while the load runs is skipped")
                .isNull();
        assertThat(executor.pending()).isEqualTo(1);

        executor.runAll();

        assertThat(cache.get("a")).isEqualTo("a-1");
        assertThat(executor.pending()).as("a hit schedules nothing").isEqualTo(0);
        assertThat(loader.calls).isEqualTo(1);
    }

    @Test
    void aDirtyEntryIsServedStaleWhileItsReloadRuns() {
        cache.get("a");
        executor.runAll();

        cache.markDirty();

        assertThat(cache.get("a")).as("the stale value stays on screen").isEqualTo("a-1");
        assertThat(executor.pending()).isEqualTo(1);

        executor.runAll();

        assertThat(cache.get("a")).isEqualTo("a-2");
    }

    @Test
    void aFailedKeyIsNotRetriedUntilMarkDirty() {
        loader.failing = true;

        assertThat(cache.get("a")).isNull();
        executor.runAll();

        assertThat(cache.get("a"))
                .as("the failure is not retried on every fetch")
                .isNull();
        assertThat(executor.pending()).isEqualTo(0);

        cache.markDirty();

        assertThat(cache.get("a")).isNull();
        assertThat(executor.pending()).as("a poll retries the failed key").isEqualTo(1);
    }

    @Test
    void retryFailedRetriesWithoutMarkingCachedEntriesDirty() {
        cache.get("a");
        executor.runAll();
        loader.failing = true;
        cache.get("b");
        executor.runAll();

        cache.retryFailed();

        assertThat(cache.get("a")).as("a cached entry is not reloaded").isEqualTo("a-1");
        assertThat(executor.pending()).isEqualTo(0);
        assertThat(cache.get("b")).isNull();
        assertThat(executor.pending()).as("the failed key may be retried").isEqualTo(1);
    }

    @Test
    void invalidateDropsALoadThatLandsLate() {
        cache.get("a");
        cache.invalidate();
        executor.runAll();

        assertThat(cache.get("a")).as("the answer for the old epoch is dropped").isNull();
        assertThat(executor.pending()).as("the miss schedules a fresh load").isEqualTo(1);
    }

    @Test
    void reloadForcesAFreshLoadOfACachedKey() {
        cache.get("a");
        executor.runAll();

        cache.reload("a");

        assertThat(executor.pending()).isEqualTo(1);
        executor.runAll();
        assertThat(loader.calls).isEqualTo(2);
        assertThat(cache.get("a")).isEqualTo("a-2");
    }

    @Test
    void isLoadingTracksTheLoadsInFlight() {
        assertThat(cache.isLoading()).isFalse();

        cache.get("a");
        assertThat(cache.isLoading()).as("a miss starts a load").isTrue();
        cache.get("a");
        assertThat(cache.isLoading()).as("a second miss stacks nothing").isTrue();

        executor.runAll();
        assertThat(cache.isLoading()).as("a landed load ends the wait").isFalse();
    }

    @Test
    void invalidateClearsIsLoadingEvenWhileALoadStillRuns() {
        cache.get("a");
        cache.invalidate();

        assertThat(cache.isLoading())
                .as("the epoch guard drops the old answer, so it no longer counts as loading")
                .isFalse();
    }

    @Test
    void settledRunsOnTheUiThreadThroughAccess() {
        try (var _ = new TestUi()) {
            cache.get("a");
            executor.runAll();

            assertThat(settled).containsExactly("a=a-1/null");
        }
    }

    @Test
    void withoutACurrentUiTheLandedValueWaitsInTheCache() {
        cache.get("a");
        executor.runAll();

        assertThat(settled).isEmpty();
        assertThat(cache.get("a")).isEqualTo("a-1");
    }

    private static final class FakeLoader implements AsyncPageCache.Loader<String, String> {
        private int calls;
        private boolean failing;

        @Override
        public String load(String key) {
            calls++;
            if (failing) {
                throw new DataAccessException("broken", null);
            }
            return key + "-" + calls;
        }
    }
}
