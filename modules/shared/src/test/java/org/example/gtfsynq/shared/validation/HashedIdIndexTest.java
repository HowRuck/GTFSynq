package org.example.gtfsynq.shared.validation;

import static org.assertj.core.api.Assertions.*;

import java.util.HashSet;
import java.util.concurrent.ThreadLocalRandom;
import org.junit.jupiter.api.Test;

class HashedIdIndexTest {

    @Test
    void tracksMembershipAcrossGrowth() {
        var index = new HashedIdIndex(100_000);
        var expected = new HashSet<String>();
        for (var i = 0; i < 5_000; i++) {
            var id = "stop-" + i;
            assertThat(index.add(id)).isEqualTo(HashedIdIndex.IdSlot.ADDED);
            expected.add(id);
        }
        assertThat(index.size()).isEqualTo(expected.size());
        assertThat(index.truncated()).isFalse();
        for (var id : expected) {
            assertThat(index.contains(id)).as(id).isTrue();
        }
        assertThat(index.contains("stop-5000")).isFalse();
        assertThat(index.contains("")).isFalse();
    }

    @Test
    void reportsRepeatedIdsAsPresent() {
        var index = new HashedIdIndex(1_000);
        assertThat(index.add("trip-1")).isEqualTo(HashedIdIndex.IdSlot.ADDED);
        assertThat(index.add("trip-1")).isEqualTo(HashedIdIndex.IdSlot.PRESENT);
        assertThat(index.size()).isEqualTo(1);
    }

    @Test
    void stopsTrackingAtTheConfiguredLimit() {
        var index = new HashedIdIndex(16);
        for (var i = 0; i < 16; i++) {
            assertThat(index.add("id-" + i)).isEqualTo(HashedIdIndex.IdSlot.ADDED);
        }
        assertThat(index.truncated()).isFalse();
        assertThat(index.add("id-16")).isEqualTo(HashedIdIndex.IdSlot.UNTRACKED);
        assertThat(index.truncated()).isTrue();
        // Ids tracked before the limit stay queryable, and repeats are still recognised.
        assertThat(index.contains("id-0")).isTrue();
        assertThat(index.add("id-0")).isEqualTo(HashedIdIndex.IdSlot.PRESENT);
    }

    @Test
    void approximatesAHashSetOverManyIds() {
        // Exercises collisions and growth at a scale where a broken probe would show up.
        var index = new HashedIdIndex(300_000);
        var expected = new HashSet<String>();
        var random = ThreadLocalRandom.current();
        for (var i = 0; i < 200_000; i++) {
            var id = Long.toString(random.nextLong(), 36) + "-" + i;
            expected.add(id);
            index.add(id);
        }
        assertThat(index.size()).isEqualTo(expected.size());
        for (var id : expected) {
            assertThat(index.contains(id)).as(id).isTrue();
        }
        for (var i = 0; i < 1_000; i++) {
            assertThat(index.contains("absent-" + i)).isFalse();
        }
    }
}
