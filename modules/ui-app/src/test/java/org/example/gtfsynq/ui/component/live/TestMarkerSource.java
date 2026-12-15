package org.example.gtfsynq.ui.component.live;

import org.example.gtfsynq.ui.data.MarkerSnapshot;
import org.example.gtfsynq.ui.data.MarkerSource;

/// A marker source with no backend behind it: one fixed snapshot, or a query that fails the way a
/// call to an unreachable API does.
final class TestMarkerSource implements MarkerSource {

    private static final long DEADLINE_SECONDS = 5;

    private final MarkerSnapshot snapshot;

    private int calls;

    private TestMarkerSource(MarkerSnapshot snapshot) {
        this.snapshot = snapshot;
    }

    /// A source that answers with this snapshot every time it is asked.
    static TestMarkerSource replying(MarkerSnapshot snapshot) {
        return new TestMarkerSource(snapshot);
    }

    /// A source whose query throws, which is what the panel sees when the API cannot be reached.
    static TestMarkerSource failing() {
        return new TestMarkerSource(null);
    }

    @Override
    public MarkerSnapshot tripMarkers() {
        calls++;
        if (snapshot == null) {
            throw new IllegalStateException("api unreachable");
        }
        return snapshot;
    }

    /// How many times the panel queried this source, so a push test can assert it did not.
    int calls() {
        return calls;
    }

    @Override
    public long markerDeadlineSeconds() {
        return DEADLINE_SECONDS;
    }
}
