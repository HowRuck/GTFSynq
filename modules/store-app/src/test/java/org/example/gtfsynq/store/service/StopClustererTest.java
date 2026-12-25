package org.example.gtfsynq.store.service;

import static org.assertj.core.api.Assertions.*;

import java.util.List;
import java.util.Map;
import org.example.gtfsynq.store.adapter.outbound.database.StaticStopMergeRepository.StopPair;
import org.junit.jupiter.api.Test;

class StopClustererTest {

    @Test
    void transitivePairsLandInOneClusterKeyedByTheSmallestMember() {
        var pairs = List.of(new StopPair("sncf", "b", "entur", "a"), new StopPair("entur", "a", "ovapi", "c"));

        var clusters = StopClusterer.clusterKeys(pairs);

        var expectedKey = StopClusterer.key("entur", "a");
        assertThat(clusters)
                .as("A~B and B~C must merge transitively even though A and C never matched")
                .containsExactlyInAnyOrderEntriesOf(Map.of(
                        StopClusterer.key("entur", "a"), expectedKey,
                        StopClusterer.key("sncf", "b"), expectedKey,
                        StopClusterer.key("ovapi", "c"), expectedKey));
    }

    @Test
    void disjointPairsStayInSeparateClusters() {
        var pairs = List.of(new StopPair("entur", "a", "sncf", "b"), new StopPair("ovapi", "c", "sncf", "d"));

        var clusters = StopClusterer.clusterKeys(pairs);

        assertThat(clusters)
                .containsEntry(StopClusterer.key("entur", "a"), StopClusterer.key("entur", "a"))
                .containsEntry(StopClusterer.key("sncf", "b"), StopClusterer.key("entur", "a"))
                .containsEntry(StopClusterer.key("ovapi", "c"), StopClusterer.key("ovapi", "c"))
                .containsEntry(StopClusterer.key("sncf", "d"), StopClusterer.key("ovapi", "c"));
    }

    @Test
    void repeatedAndReversedPairsChangeNothing() {
        var pairs = List.of(
                new StopPair("entur", "a", "sncf", "b"),
                new StopPair("sncf", "b", "entur", "a"),
                new StopPair("entur", "a", "sncf", "b"));

        var clusters = StopClusterer.clusterKeys(pairs);

        assertThat(clusters).hasSize(2);
        assertThat(clusters.get(StopClusterer.key("sncf", "b"))).isEqualTo(StopClusterer.key("entur", "a"));
    }

    @Test
    void noPairsMeansNoMembers() {
        assertThat(StopClusterer.clusterKeys(List.of())).isEmpty();
    }
}
