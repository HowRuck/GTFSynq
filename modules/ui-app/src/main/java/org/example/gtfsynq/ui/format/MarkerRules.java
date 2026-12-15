package org.example.gtfsynq.ui.format;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import org.example.gtfsynq.ui.data.TripPosition;
import org.jspecify.annotations.Nullable;

/// Rules over the live-trip snapshot: how long a snapshot stays trustworthy, and a content
/// fingerprint that lets an unchanged reply skip the whole marker payload build.
public final class MarkerRules {

    /// Markers older than this are too out of date to trust, so the map is locked until a refresh.
    public static final Duration MAX_MARKER_AGE = Duration.ofMinutes(15);

    private MarkerRules() {}

    /// Whether markers computed at {@code computedAt} are too old to show at {@code now}.
    public static boolean isStale(@Nullable Instant computedAt, Instant now) {
        return computedAt != null && Duration.between(computedAt, now).compareTo(MAX_MARKER_AGE) > 0;
    }

    /// Content fingerprint of the snapshot. A record hashes by value over every field the marker
    /// renders, so an unchanged reply — which the API cache and the store's deduplication make
    /// common — skips label building, marker spreading and the multi-megabyte JSON serialisation.
    public static long fingerprint(List<TripPosition> trips) {
        var hash = 1L;
        for (var trip : trips) {
            hash = 31 * hash + trip.hashCode();
        }
        return hash;
    }
}
