package org.example.gtfsynq.ui.format;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import org.example.gtfsynq.shared.protocol.query.TripMarker;

/// Rules over the raw live-trip snapshot: how long a snapshot stays trustworthy, and a content
/// fingerprint that lets an unchanged reply skip the whole marker payload build.
public final class MarkerRules {

    /// Markers older than this are too out of date to trust, so the map is locked until a refresh.
    public static final Duration MAX_MARKER_AGE = Duration.ofMinutes(15);

    private MarkerRules() {}

    /// Whether markers computed at {@code computedAt} are too old to show at {@code now}.
    public static boolean isStale(Instant computedAt, Instant now) {
        return computedAt != null && Duration.between(computedAt, now).compareTo(MAX_MARKER_AGE) > 0;
    }

    /// Content fingerprint of the raw snapshot. Protobuf messages hash by value, so an unchanged
    /// reply — which the API cache and the store's deduplication make common — skips label building,
    /// marker spreading and the multi-megabyte JSON serialisation.
    public static long fingerprint(List<TripMarker> markers) {
        var hash = 1L;
        for (var marker : markers) {
            hash = 31 * hash + marker.hashCode();
        }
        return hash;
    }
}
