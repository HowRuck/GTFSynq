package org.example.gtfsynq.shared.model.dto;

import static org.assertj.core.api.Assertions.*;

import com.google.transit.realtime.GtfsRealtime.TripDescriptor;
import java.time.Instant;
import org.junit.jupiter.api.Test;

/// Covers the stable trip identity used by store deduplication: trip_id and start_date when the
/// feed publishes a trip_id, otherwise the FeedEntity id, scoped to the feed.
class TripDescriptorDtoTest {

    private static final String FEED = "gtfs-de";

    private static final Instant FEED_TS = Instant.parse("2026-11-01T12:00:00Z");

    @Test
    void keepsOneTripKeyWhenTheFeedRenumbersItsEntities() {
        var trip = TripDescriptor.newBuilder()
                .setTripId("trip-1")
                .setStartDate("20261101")
                .setRouteId("route-1")
                .setStartTime("08:00:00")
                .build();

        var first = TripDescriptorDto.fromEntity(trip, FEED, "entity-1", FEED_TS);
        var second = TripDescriptorDto.fromEntity(trip, FEED, "entity-2", FEED_TS);

        assertThat(second.id())
                .as("a renumbered entity id must not create a new trip key")
                .isEqualTo(first.id());
    }

    @Test
    void identifiesATripByTripIdAndStartDateRatherThanRouteOrStartTime() {
        var first = descriptor(TripDescriptor.newBuilder()
                .setTripId("trip-1")
                .setStartDate("20261101")
                .setRouteId("route-1")
                .setStartTime("08:00:00")
                .build());
        var second = descriptor(TripDescriptor.newBuilder()
                .setTripId("trip-1")
                .setStartDate("20261101")
                .setRouteId("route-2")
                .setStartTime("08:05:00")
                .build());

        assertThat(second.id())
                .as("only trip_id and start_date define the trip identity")
                .isEqualTo(first.id());
    }

    @Test
    void distinguishesTripIdsAndStartDates() {
        var base = descriptor(TripDescriptor.newBuilder()
                .setTripId("trip-1")
                .setStartDate("20261101")
                .build());
        var otherTrip = descriptor(TripDescriptor.newBuilder()
                .setTripId("trip-2")
                .setStartDate("20261101")
                .build());
        var otherDate = descriptor(TripDescriptor.newBuilder()
                .setTripId("trip-1")
                .setStartDate("20261102")
                .build());
        var noDate = descriptor(TripDescriptor.newBuilder().setTripId("trip-1").build());

        assertThat(otherTrip.id()).isNotEqualTo(base.id());
        assertThat(otherDate.id()).isNotEqualTo(base.id());
        assertThat(noDate.id()).isNotEqualTo(base.id());
    }

    @Test
    void fallsBackToTheEntityIdWhenTripIdIsAbsent() {
        // HSL publishes route, start date and start time, but no trip id.
        var first = TripDescriptorDto.fromEntity(
                TripDescriptor.newBuilder()
                        .setRouteId("31M1")
                        .setStartDate("20261101")
                        .setStartTime("16:26:00")
                        .build(),
                "helsinki-hsl",
                "7990512197997432",
                FEED_TS);
        var sameEntity = TripDescriptorDto.fromEntity(
                TripDescriptor.newBuilder()
                        .setRouteId("31M2")
                        .setStartDate("20261102")
                        .setStartTime("16:30:00")
                        .build(),
                "helsinki-hsl",
                "7990512197997432",
                FEED_TS);
        var otherEntity = TripDescriptorDto.fromEntity(
                TripDescriptor.newBuilder().setRouteId("31M1").build(), "helsinki-hsl", "7990512197997433", FEED_TS);

        assertThat(sameEntity.id())
                .as("without trip_id the entity id alone is the stable key")
                .isEqualTo(first.id());
        assertThat(otherEntity.id()).isNotEqualTo(first.id());
    }

    @Test
    void scopesTheStableIdentityToTheFeed() {
        var trip = TripDescriptor.newBuilder()
                .setTripId("trip-1")
                .setStartDate("20261101")
                .build();
        var entityOnly = TripDescriptor.newBuilder().setRouteId("route-1").build();

        assertThat(TripDescriptorDto.fromEntity(trip, "feed-b", "entity-1", FEED_TS)
                        .id())
                .isNotEqualTo(TripDescriptorDto.fromEntity(trip, "feed-a", "entity-1", FEED_TS)
                        .id());
        assertThat(TripDescriptorDto.fromEntity(entityOnly, "feed-b", "entity-1", FEED_TS)
                        .id())
                .isNotEqualTo(TripDescriptorDto.fromEntity(entityOnly, "feed-a", "entity-1", FEED_TS)
                        .id());
    }

    @Test
    void distinguishesTheEntityFallbackFromAMatchingTripId() {
        var trip = TripDescriptorDto.fromEntity(
                TripDescriptor.newBuilder().setTripId("shared").build(), FEED, "entity-1", FEED_TS);
        var entity = TripDescriptorDto.fromEntity(
                TripDescriptor.newBuilder().setRouteId("route-1").build(), FEED, "shared", FEED_TS);

        assertThat(entity.id()).isNotEqualTo(trip.id());
    }

    private static TripDescriptorDto descriptor(TripDescriptor trip) {
        return TripDescriptorDto.fromEntity(trip, FEED, "entity-1", FEED_TS);
    }
}
