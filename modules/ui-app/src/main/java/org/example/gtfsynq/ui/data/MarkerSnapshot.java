package org.example.gtfsynq.ui.data;

import java.time.Instant;
import java.util.List;

/// Every live trip that has a position, and when the API computed the snapshot.
///
/// The reply's own type stays in the client that maps it, so the map, its lock and its fingerprint
/// rules only see plain values.
///
/// @param computedAt when the API computed the markers; the client's own clock when the reply does
///     not say, so an old-but-unmarked snapshot is not treated as stale
public record MarkerSnapshot(List<TripPosition> trips, Instant computedAt) {

    /// Copies the trips so a caller cannot change the snapshot through its list.
    public MarkerSnapshot {
        trips = List.copyOf(trips);
    }
}
