package org.example.gtfsynq.store.service;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;

import java.time.Duration;
import org.example.gtfsynq.store.adapter.outbound.database.PersistenceException;
import org.example.gtfsynq.store.adapter.outbound.database.TripUpdateRepository;
import org.example.gtfsynq.store.config.LatestStopConfig;
import org.junit.jupiter.api.Test;

class LatestStopAdvancerTest {

    @Test
    void advancesWithTheConfiguredBatchSize() {
        var repository = new FakeRepository();
        var advancer = new LatestStopAdvancer(repository, config(250));

        advancer.advanceDueLatestStops();

        assertEquals(250, repository.lastLimit, "the scheduler run must use the configured batch size");
    }

    @Test
    void aFailedRunIsSwallowedSoTheNextTickRetries() {
        var repository = new FakeRepository();
        repository.failing = true;
        var advancer = new LatestStopAdvancer(repository, config(250));

        assertDoesNotThrow(
                advancer::advanceDueLatestStops,
                "a database fault must not cancel the scheduler and must be retried on the next run");
    }

    private static LatestStopConfig config(int batchSize) {
        return new LatestStopConfig() {
            @Override
            public Duration advanceInterval() {
                return Duration.ofSeconds(10);
            }

            @Override
            public int advanceBatchSize() {
                return batchSize;
            }
        };
    }

    private static final class FakeRepository extends TripUpdateRepository {

        private int lastLimit;

        private boolean failing;

        private FakeRepository() {
            super(null);
        }

        @Override
        public int advanceDueLatestStops(int limit) {
            if (failing) {
                throw new PersistenceException(new java.sql.SQLException("connection reset", "08006"));
            }
            lastLimit = limit;
            return 1;
        }
    }
}
