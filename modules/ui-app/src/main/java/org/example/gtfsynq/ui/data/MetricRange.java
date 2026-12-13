package org.example.gtfsynq.ui.data;

import java.time.Duration;
import java.time.Instant;

/// What the metrics screen asks for: a rolling window that ends at the moment of the load, or the
/// two instants a user typed.
///
/// The choice is kept rather than the window it resolves to, because a rolling range anchored when
/// it was picked would stop following the clock: a refresh half an hour later would still ask for
/// the hour that began when the user chose "last hour". An absolute range is the opposite promise,
/// which is why resolving one ignores the instant of the load.
public sealed interface MetricRange {

    /// The window this range covers at `now`.
    MetricWindow resolve(Instant now);

    /// The last `span` up to `now`, re-anchored at every load.
    record Last(Duration span) implements MetricRange {

        @Override
        public MetricWindow resolve(Instant now) {
            return MetricWindow.last(span, now);
        }
    }

    /// The two instants the user picked; it stays where they put it.
    record Between(Instant start, Instant end) implements MetricRange {

        @Override
        public MetricWindow resolve(Instant now) {
            return new MetricWindow(start, end);
        }
    }

    /// The last `span`, the rolling choice a preset makes.
    static Last last(Duration span) {
        return new Last(span);
    }
}
