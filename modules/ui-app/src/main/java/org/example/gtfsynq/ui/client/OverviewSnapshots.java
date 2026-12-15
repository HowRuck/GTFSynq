package org.example.gtfsynq.ui.client;

import com.google.protobuf.Timestamp;
import java.time.Instant;
import org.example.gtfsynq.shared.protocol.query.FeedHealthCounts;
import org.example.gtfsynq.shared.protocol.query.OverviewReply;
import org.example.gtfsynq.ui.data.OverviewSnapshot;
import org.jspecify.annotations.Nullable;

/// Translates the overview reply into the console's own snapshot.
///
/// The one place that reads the reply's presence flags and adds up the realtime feeds, so the
/// landing page and its cards only ever see plain values.
final class OverviewSnapshots {

    private OverviewSnapshots() {}

    static OverviewSnapshot of(OverviewReply reply, Instant polledAt) {
        var realtimeHealth = health(reply.getRealtimeHealth());
        return new OverviewSnapshot(
                reply.getStaticFeeds(),
                realtimeHealth.total(),
                reply.getRoutes(),
                reply.getStops(),
                reply.getTrips(),
                reply.getLiveTripUpdates(),
                reply.getLiveStopTimeUpdates(),
                health(reply.getStaticHealth()),
                realtimeHealth,
                instant(reply.hasLastTripUpdateAt(), reply.getLastTripUpdateAt()),
                polledAt);
    }

    private static OverviewSnapshot.FeedHealth health(FeedHealthCounts counts) {
        return new OverviewSnapshot.FeedHealth(
                counts.getHealthy(), counts.getWarning(), counts.getError(), counts.getUnknown());
    }

    private static @Nullable Instant instant(boolean present, Timestamp value) {
        return present && !(value.getSeconds() == 0 && value.getNanos() == 0)
                ? Instant.ofEpochSecond(value.getSeconds(), value.getNanos())
                : null;
    }
}
