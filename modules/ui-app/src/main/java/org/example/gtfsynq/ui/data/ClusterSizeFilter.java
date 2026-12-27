package org.example.gtfsynq.ui.data;

import java.util.List;
import org.jspecify.annotations.Nullable;

/// A size preset of the merged stop-cluster filter: the bounds it puts on a cluster's member
/// count (feed-local stops merged into it) and feed count. A {@code null} bound is unbounded, and
/// the {@code key} names the preset in the translation bundles.
public record ClusterSizeFilter(
        String key,
        @Nullable Integer minMemberCount,
        @Nullable Integer maxMemberCount,
        @Nullable Integer minFeedCount) {

    /// One feed-local stop: the cluster merges nothing.
    public static final ClusterSizeFilter SINGLE = new ClusterSizeFilter("single", 1, 1, null);

    /// Two or more feed-local stops merged into one physical stop.
    public static final ClusterSizeFilter MERGED = new ClusterSizeFilter("merged", 2, null, null);

    /// The cluster spans two or more feeds.
    public static final ClusterSizeFilter MULTI_FEED = new ClusterSizeFilter("multiFeed", null, null, 2);

    /// The presets the filter offers, in display order.
    public static final List<ClusterSizeFilter> PRESETS = List.of(SINGLE, MERGED, MULTI_FEED);
}
