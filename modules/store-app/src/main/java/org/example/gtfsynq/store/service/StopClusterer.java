package org.example.gtfsynq.store.service;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.example.gtfsynq.store.adapter.outbound.database.StaticStopMergeRepository.StopPair;

/// Clusters matched cross-feed stop pairs into physical stops with a union-find, so the match is
/// transitive: A~B and B~C land in one cluster even when A and C never matched directly.
///
/// The cluster key is the lexicographically smallest member key, which keeps it stable across
/// recomputes as long as that member still exists.
public interface StopClusterer {

    /// Separates feed id and stop id in a member key; cannot appear in a GTFS id.
    char KEY_SEPARATOR = '\u001f';

    /// Maps every stop that matched at least once to its cluster key.
    static Map<String, String> clusterKeys(List<StopPair> pairs) {
        var parent = new HashMap<String, String>();
        for (var pair : pairs) {
            union(parent, key(pair.feedA(), pair.stopA()), key(pair.feedB(), pair.stopB()));
        }
        var clusters = new HashMap<String, String>();
        for (var member : parent.keySet()) {
            clusters.put(member, find(parent, member));
        }
        return clusters;
    }

    static String key(String feedId, String stopId) {
        return feedId + KEY_SEPARATOR + stopId;
    }

    static void union(Map<String, String> parent, String a, String b) {
        var rootA = find(parent, a);
        var rootB = find(parent, b);
        if (rootA.equals(rootB)) {
            return;
        }
        if (rootA.compareTo(rootB) < 0) {
            parent.put(rootB, rootA);
        } else {
            parent.put(rootA, rootB);
        }
    }

    static String find(Map<String, String> parent, String key) {
        var root = parent.computeIfAbsent(key, k -> k);
        while (!root.equals(parent.get(root))) {
            root = parent.get(root);
        }
        var current = key;
        while (!current.equals(root)) {
            var next = parent.get(current);
            parent.put(current, root);
            current = next;
        }
        return root;
    }
}
