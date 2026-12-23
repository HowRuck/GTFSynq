package org.example.gtfsynq.api.repository;

import static org.assertj.core.api.Assertions.*;

import java.time.OffsetDateTime;
import java.util.List;
import org.example.gtfsynq.api.dto.StopTimeUpdateDto;
import org.junit.jupiter.api.Test;

class TripStopMergeTest {

    @Test
    void fillsStopCoordinatesFromTheStaticSchedule() {
        var schedule = stop(1, "Central", 52.52, 13.405, false);
        var live = stop(1, null, null, null, true);

        var merged = TripStopMerge.merge(List.of(schedule), List.of(live)).getFirst();

        assertThat(merged.stopName()).isEqualTo("Central");
        assertThat(merged.lat()).isEqualTo(52.52);
        assertThat(merged.lon()).isEqualTo(13.405);
    }

    @Test
    void keepsLiveCoordinatesWhenTheFeedResolvesTheStop() {
        var schedule = stop(1, "Old name", 52.52, 13.405, false);
        var live = stop(1, "New name", 52.53, 13.41, true);

        var merged = TripStopMerge.merge(List.of(schedule), List.of(live)).getFirst();

        assertThat(merged.stopName()).isEqualTo("New name");
        assertThat(merged.lat()).isEqualTo(52.53);
        assertThat(merged.lon()).isEqualTo(13.41);
    }

    @Test
    void leavesCoordinatesAbsentWhenNoStaticStopMatches() {
        var merged = TripStopMerge.merge(List.of(), List.of(stop(1, null, null, null, true)))
                .getFirst();

        assertThat(merged.lat()).isNull();
        assertThat(merged.lon()).isNull();
    }

    @Test
    void keepsTheStoredDelayWithoutDerivingOne() {
        var scheduledArrival = OffsetDateTime.parse("2026-11-01T16:27:54+01:00");
        var schedule = stopTimes(null, null, scheduledArrival, null, null, scheduledArrival, false);
        var live = stopTimes(
                scheduledArrival.plusSeconds(180), 42, null, scheduledArrival.plusSeconds(180), 7, null, true);

        var merged = TripStopMerge.merge(List.of(schedule), List.of(live)).getFirst();

        assertThat(merged.arrivalDelay()).isEqualTo(42);
        assertThat(merged.departureDelay()).isEqualTo(7);
    }

    @Test
    void leavesTheDelayAbsentWhenTheRowStoresNone() {
        var predicted = OffsetDateTime.parse("2026-11-01T16:30:54+01:00");
        var scheduled = predicted.minusSeconds(180);
        var schedule = stopTimes(null, null, scheduled, null, null, scheduled, false);

        var merged = TripStopMerge.merge(
                        List.of(schedule), List.of(stopTimes(predicted, null, null, predicted, null, null, true)))
                .getFirst();

        assertThat(merged.arrivalDelay())
                .as("the read path no longer derives a delay")
                .isNull();
        assertThat(merged.departureDelay()).isNull();
    }

    private static StopTimeUpdateDto stopTimes(
            OffsetDateTime arrival,
            Integer arrivalDelay,
            OffsetDateTime scheduledArrival,
            OffsetDateTime departure,
            Integer departureDelay,
            OffsetDateTime scheduledDeparture,
            boolean realtime) {
        return new StopTimeUpdateDto(
                1,
                1,
                "stop-1",
                arrival,
                arrivalDelay,
                scheduledArrival,
                departure,
                departureDelay,
                scheduledDeparture,
                null,
                null,
                "Stop 1",
                null,
                null,
                null,
                realtime);
    }

    private static StopTimeUpdateDto stop(int sequence, String stopName, Double lat, Double lon, boolean realtime) {
        return new StopTimeUpdateDto(
                1,
                sequence,
                "stop-" + sequence,
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                stopName,
                lat,
                lon,
                null,
                realtime);
    }
}
