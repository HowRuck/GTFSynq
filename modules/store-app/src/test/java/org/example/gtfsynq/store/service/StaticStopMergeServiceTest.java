package org.example.gtfsynq.store.service;

import static org.assertj.core.api.Assertions.*;

import java.sql.SQLException;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import org.example.gtfsynq.store.adapter.outbound.database.StaticStopMergeRepository;
import org.example.gtfsynq.store.adapter.outbound.database.StaticStopMergeRepository.MergeStats;
import org.example.gtfsynq.store.adapter.outbound.database.StaticStopMergeRepository.StopPair;
import org.example.gtfsynq.store.config.StaticMergeProperties;
import org.example.gtfsynq.store.service.StaticStopMergeService.Outcome;
import org.junit.jupiter.api.Test;

class StaticStopMergeServiceTest {

    @Test
    void disabledMergeNeverTouchesTheDatabase() {
        var repository = new FakeRepository();
        var service = new StaticStopMergeService(repository, properties(false));

        var outcome = service.mergeIfDirty();

        assertThat(outcome).isEqualTo(Outcome.DISABLED);
        assertThat(repository.calls).isZero();
    }

    @Test
    void nothingToDoWhenEveryFeedDigestWasAlreadyMerged() {
        var repository = new FakeRepository();
        repository.dirty = false;
        var service = new StaticStopMergeService(repository, properties(true));

        var outcome = service.mergeIfDirty();

        assertThat(outcome).isEqualTo(Outcome.UP_TO_DATE);
        assertThat(repository.calls).isEqualTo(1);
    }

    @Test
    void dirtyFeedsTriggerAClusteredRewrite() {
        var repository = new FakeRepository();
        repository.dirty = true;
        repository.pairs = List.of(new StopPair("entur", "a", "sncf", "b"), new StopPair("sncf", "b", "ovapi", "c"));
        var service = new StaticStopMergeService(repository, properties(true));

        var outcome = service.mergeIfDirty();

        assertThat(outcome).isEqualTo(Outcome.MERGED);
        assertThat(repository.lastPairCount).isEqualTo(2);
        assertThat(repository.lastMembers)
                .as("the transitive pair chain must reach the repository as one cluster")
                .containsEntry(StopClusterer.key("ovapi", "c"), StopClusterer.key("entur", "a"))
                .containsEntry(StopClusterer.key("sncf", "b"), StopClusterer.key("entur", "a"));
    }

    @Test
    void aDatabaseFaultIsReportedAsFailedAndLeavesTheMergeTablesAlone() {
        var repository = new FakeRepository();
        repository.dirty = true;
        repository.failing = true;
        var service = new StaticStopMergeService(repository, properties(true));

        var outcome = service.mergeIfDirty();

        assertThat(outcome).isEqualTo(Outcome.FAILED);
        assertThat(repository.lastMembers).isNull();
    }

    private static StaticMergeProperties properties(boolean enabled) {
        return new StaticMergeProperties() {
            @Override
            public boolean enabled() {
                return enabled;
            }

            @Override
            public Duration interval() {
                return Duration.ofMinutes(5);
            }

            @Override
            public double radiusMeters() {
                return 100;
            }

            @Override
            public double nameThreshold() {
                return 0.6;
            }

            @Override
            public List<Integer> locationTypes() {
                return List.of(0);
            }
        };
    }

    private static final class FakeRepository extends StaticStopMergeRepository {
        boolean dirty;
        boolean failing;
        List<StopPair> pairs = List.of();
        int calls;
        int lastPairCount = -1;
        Map<String, String> lastMembers;

        FakeRepository() {
            super(null);
        }

        @Override
        public boolean mergeNeeded() throws SQLException {
            calls++;
            if (failing) {
                throw new SQLException("pgtest-fault");
            }
            return dirty;
        }

        @Override
        public List<StopPair> candidatePairs(double radiusMeters, double nameThreshold, List<Integer> locationTypes)
                throws SQLException {
            calls++;
            if (failing) {
                throw new SQLException("pgtest-fault");
            }
            return pairs;
        }

        @Override
        public MergeStats replaceMergeTables(Map<String, String> memberClusterKeys, int pairCount) throws SQLException {
            calls++;
            if (failing) {
                throw new SQLException("pgtest-fault");
            }
            lastMembers = memberClusterKeys;
            lastPairCount = pairCount;
            return new MergeStats(pairCount, memberClusterKeys.size(), memberClusterKeys.size());
        }
    }
}
