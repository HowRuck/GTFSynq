package org.example.gtfsynq.store.adapter.outbound.database;

import static org.assertj.core.api.Assertions.*;

import com.google.transit.realtime.GtfsRealtime.TripUpdate.StopTimeUpdate.ScheduleRelationship;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.example.gtfsynq.shared.model.dto.TripDescriptorDto;
import org.example.gtfsynq.shared.model.dto.TripStopTimeUpdateDto;
import org.example.gtfsynq.shared.model.dto.TripUpdateDto;
import org.example.gtfsynq.store.adapter.outbound.database.StopSequenceResolver.StaticStopTime;
import org.example.gtfsynq.store.adapter.outbound.database.StopSequenceResolver.TripKey;
import org.junit.jupiter.api.Test;

class EffectiveDelayResolverTest {

    private static final String FEED = "feed";

    private static final Instant FEED_TS = Instant.parse("2026-11-01T12:00:00Z");

    private static final LocalDate SERVICE_DATE = LocalDate.of(2026, 11, 1);

    private static final Instant SCHEDULED = Instant.parse("2026-11-01T12:00:00Z");

    private final EffectiveDelayResolver resolver = new EffectiveDelayResolver();

    @Test
    void keepsAPublishedDelayInsteadOfDerivingOne() {
        var predicted = SCHEDULED.plusSeconds(180);
        var row = row(1, predicted, 42, predicted, 7, ScheduleRelationship.SCHEDULED);

        var resolved = resolve(row, schedule("UTC"));

        assertThat(resolved.delaySeconds())
                .as("the published arrival delay wins")
                .isEqualTo(42);
        assertThat(resolved.effectiveArrivalTime()).isEqualTo(predicted);
        assertThat(resolved.effectiveDepartureTime()).isEqualTo(predicted);
    }

    @Test
    void derivesTheArrivalDelayOfATimeOnlyPrediction() {
        var predicted = SCHEDULED.plusSeconds(180);
        var row = row(1, predicted, null, null, null, ScheduleRelationship.SCHEDULED);

        var resolved = resolve(row, schedule("UTC"));

        assertThat(resolved.delaySeconds()).isEqualTo(180);
        assertThat(resolved.effectiveArrivalTime()).isEqualTo(predicted);
        assertThat(resolved.effectiveDepartureTime())
                .as("the stop's delay places the departure on the plan when no departure is predicted")
                .isEqualTo(predicted);
    }

    @Test
    void prefersAPublishedDepartureDelayOverADerivedArrivalDelay() {
        var predictedArrival = SCHEDULED.plusSeconds(180);
        var row = row(1, predictedArrival, null, null, 7, ScheduleRelationship.SCHEDULED);

        var resolved = resolve(row, schedule("UTC"));

        assertThat(resolved.delaySeconds())
                .as("a published value wins over a derived one")
                .isEqualTo(7);
    }

    @Test
    void derivesTheDepartureDelayWhenOnlyADepartureIsPublished() {
        var predicted = SCHEDULED.plusSeconds(90);
        var row = row(1, null, null, predicted, null, ScheduleRelationship.SCHEDULED);

        var resolved = resolve(row, schedule("UTC"));

        assertThat(resolved.delaySeconds()).isEqualTo(90);
        assertThat(resolved.effectiveDepartureTime()).isEqualTo(predicted);
    }

    @Test
    void placesTheArrivalFromADepartureOnlyDelay() {
        var row = row(1, null, null, null, 120, ScheduleRelationship.SCHEDULED);

        var resolved = resolve(row, schedule("UTC"));

        assertThat(resolved.delaySeconds()).isEqualTo(120);
        assertThat(resolved.effectiveArrivalTime()).isEqualTo(SCHEDULED.plusSeconds(120));
        assertThat(resolved.effectiveDepartureTime()).isEqualTo(SCHEDULED.plusSeconds(120));
    }

    @Test
    void keepsEachEventsOwnDelayWhenBothArePublished() {
        var row = row(1, null, 30, null, 90, ScheduleRelationship.SCHEDULED);

        var resolved = resolve(row, schedule("UTC"));

        assertThat(resolved.effectiveArrivalTime()).isEqualTo(SCHEDULED.plusSeconds(30));
        assertThat(resolved.effectiveDepartureTime()).isEqualTo(SCHEDULED.plusSeconds(90));
    }

    @Test
    void impliesEachEventsOwnDelayFromItsOwnTime() {
        var row = row(
                1, SCHEDULED.plusSeconds(120), null, SCHEDULED.plusSeconds(200), null, ScheduleRelationship.SCHEDULED);

        var resolved = resolve(row, schedule("UTC"));

        assertThat(resolved.delaySeconds())
                .as("the stop's delay is the arrival's")
                .isEqualTo(120);
        assertThat(resolved.effectiveArrivalDelay()).isEqualTo(120);
        assertThat(resolved.effectiveDepartureDelay())
                .as("the departure keeps the delay its own time implies")
                .isEqualTo(200);
    }

    @Test
    void usesTheAgencyZoneAndTheDayOverflowOfAGtfsTime() {
        // 01:10 on the next service day in Berlin (CET, +01:00) is 00:10 UTC.
        var scheduled = Instant.parse("2026-11-02T00:10:00Z");
        var predicted = scheduled.plusSeconds(300);
        var row = row(1, predicted, null, null, null, ScheduleRelationship.SCHEDULED);

        var resolved = resolve(row, schedule("Europe/Berlin", LocalTime.of(1, 10), (short) 1));

        assertThat(resolved.delaySeconds()).isEqualTo(300);
        assertThat(resolved.effectiveArrivalTime()).isEqualTo(predicted);
    }

    @Test
    void keepsAPublishedTimeWhenNoPlanIsKnown() {
        var predicted = SCHEDULED.plusSeconds(180);
        var row = row(1, predicted, null, null, null, ScheduleRelationship.SCHEDULED);

        var resolved = resolve(row, Map.of());

        assertThat(resolved.delaySeconds())
                .as("without a plan there is nothing to compare against")
                .isNull();
        assertThat(resolved.effectiveArrivalTime())
                .as("the feed's own time stays the effective time")
                .isEqualTo(predicted);
    }

    @Test
    void doesNotInventATimeForASkippedStop() {
        var row = row(1, null, null, null, null, ScheduleRelationship.SKIPPED);

        var resolved = resolve(row, schedule("UTC"));

        assertThat(resolved.delaySeconds()).isNull();
        assertThat(resolved.effectiveArrivalTime()).isNull();
        assertThat(resolved.effectiveDepartureTime()).isNull();
    }

    @Test
    void returnsTheSameUpdateWhenNothingCanBeDerived() {
        var update = update(row(1, null, null, null, null, ScheduleRelationship.SCHEDULED));

        assertThat(resolver.resolve(List.of(update), Map.of()).getFirst()).isSameAs(update);
    }

    @Test
    void onlyLooksUpTripsThatAreMissingATimeOrDelay() {
        var complete = update(row(1, SCHEDULED, 0, SCHEDULED, 0, ScheduleRelationship.SCHEDULED));
        var timeOnly = update(row(1, SCHEDULED, null, null, null, ScheduleRelationship.SCHEDULED));
        var skipped = update(row(1, null, null, null, null, ScheduleRelationship.SKIPPED));
        var withoutServiceDate = new TripUpdateDto(
                descriptor(null), List.of(row(1, SCHEDULED, null, null, null, ScheduleRelationship.SCHEDULED)));

        assertThat(EffectiveDelayResolver.keysNeedingLookup(List.of(complete))).isEqualTo(Set.of());
        assertThat(EffectiveDelayResolver.keysNeedingLookup(List.of(timeOnly)))
                .isEqualTo(Set.of(new TripKey(FEED, "trip")));
        assertThat(EffectiveDelayResolver.keysNeedingLookup(List.of(skipped))).isEqualTo(Set.of());
        assertThat(EffectiveDelayResolver.keysNeedingLookup(List.of(withoutServiceDate)))
                .isEqualTo(Set.of());
        assertThat(EffectiveDelayResolver.keysNeedingLookup(List.of(timeOnly)).contains(new TripKey(FEED, "trip")))
                .isTrue();
    }

    private TripStopTimeUpdateDto resolve(TripStopTimeUpdateDto row, Map<TripKey, List<StaticStopTime>> schedule) {
        return resolver.resolve(List.of(update(row)), schedule)
                .getFirst()
                .stopTimeUpdates()
                .getFirst();
    }

    private static Map<TripKey, List<StaticStopTime>> schedule(String timezone) {
        return schedule(timezone, LocalTime.NOON, (short) 0);
    }

    private static Map<TripKey, List<StaticStopTime>> schedule(String timezone, LocalTime arrival, Short overflowDays) {
        return Map.of(
                new TripKey(FEED, "trip"),
                List.of(new StaticStopTime("stop", 1, arrival, overflowDays, arrival, overflowDays, timezone)));
    }

    private static TripUpdateDto update(TripStopTimeUpdateDto row) {
        return new TripUpdateDto(descriptor(SERVICE_DATE), List.of(row));
    }

    private static TripDescriptorDto descriptor(LocalDate startDate) {
        return new TripDescriptorDto(
                1L, "entity", FEED, FEED_TS, "trip", "route", null, startDate, null, (short) 0, 2L);
    }

    private static TripStopTimeUpdateDto row(
            Integer stopSequence,
            Instant arrival,
            Integer arrivalDelay,
            Instant departure,
            Integer departureDelay,
            ScheduleRelationship relationship) {
        return new TripStopTimeUpdateDto(
                1L,
                FEED,
                FEED_TS,
                stopSequence,
                "stop",
                arrival,
                arrivalDelay,
                null,
                departure,
                departureDelay,
                null,
                relationship,
                null,
                9L);
    }
}
