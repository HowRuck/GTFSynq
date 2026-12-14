package org.example.gtfsynq.store.service;

import io.quarkus.scheduler.Scheduled;
import jakarta.inject.Singleton;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.example.gtfsynq.store.adapter.outbound.database.TripUpdateRepository;
import org.example.gtfsynq.store.config.LatestStopConfig;

/// Advances the derived latest-stop rows when the clock passes each trip's next stop time.
///
/// {@code rt_trip_latest_stop} is materialized against {@code now()}, but deduplication drops
/// unchanged feed updates before they reach the store, so a stable feed would otherwise never
/// rebuild a trip's row after the initial write. Each row carries the event time of its next
/// stop; this job periodically rebuilds the rows whose cursor is due, which moves the marker to
/// the stop the trip has now reached.
@Singleton
@RequiredArgsConstructor
@Slf4j
public class LatestStopAdvancer {

    private final TripUpdateRepository tripUpdateRepository;
    private final LatestStopConfig latestStopConfig;

    @Scheduled(every = "{gtfsynq.markers.advance-interval}")
    public void advanceDueLatestStops() {
        try {
            var advanced = tripUpdateRepository.advanceDueLatestStops(latestStopConfig.advanceBatchSize());
            if (advanced > 0) {
                log.debug("Advanced {} latest-stop rows to their next reached stop", advanced);
            }
        } catch (RuntimeException e) {
            log.warn("Latest-stop advance failed; the next run will retry", e);
        }
    }
}
