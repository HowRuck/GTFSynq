package org.example.gtfsynq.ui.client;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import com.google.protobuf.Timestamp;
import java.time.Instant;
import org.example.gtfsynq.shared.protocol.query.TripMarker;
import org.example.gtfsynq.shared.protocol.query.TripMarkersReply;
import org.junit.jupiter.api.Test;

/// The one place a live marker's schema is read: a field the feed did not publish must reach the map
/// as `null`, or an unset route type would draw a tram icon and an unset arrival time would say the
/// trip reached its stop in 1970.
class MarkerSnapshotsTest {

    private static final Instant REQUESTED_AT = Instant.parse("2026-12-12T09:00:00Z");

    @Test
    void mapsEveryFieldOfAFullMarker() {
        var reply = TripMarkersReply.newBuilder()
                .addItems(TripMarker.newBuilder()
                        .setLat(52.5)
                        .setLon(13.4)
                        .setRouteId("route-1")
                        .setRouteShortName("10")
                        .setRouteType(3)
                        .setTripId("trip-1")
                        .setTripShortName("Trip 1")
                        .setStopName("Central Station")
                        .setDelaySeconds(120)
                        .setReachedAt(at("2026-12-12T08:55:00Z"))
                        .setTripUpdateId(7))
                .setComputedAt(at("2026-12-12T08:59:00Z"))
                .build();

        var snapshot = MarkerSnapshots.of(reply, REQUESTED_AT);

        assertEquals(Instant.parse("2026-12-12T08:59:00Z"), snapshot.computedAt());
        var trip = snapshot.trips().getFirst();
        assertEquals(52.5, trip.latitude());
        assertEquals(13.4, trip.longitude());
        assertEquals("route-1", trip.routeId());
        assertEquals("10", trip.routeShortName());
        assertEquals(3, trip.routeType());
        assertEquals("trip-1", trip.tripId());
        assertEquals("Trip 1", trip.tripShortName());
        assertEquals("Central Station", trip.stopName());
        assertEquals(120, trip.delaySeconds());
        assertEquals(Instant.parse("2026-12-12T08:55:00Z"), trip.reachedAt());
        assertEquals(7, trip.tripUpdateId());
    }

    @Test
    void mapsAMarkerWithoutPublishedLabelsToAbsentValues() {
        var reply = TripMarkersReply.newBuilder()
                .addItems(TripMarker.newBuilder().setLat(52.5).setLon(13.4).setTripUpdateId(7))
                .build();

        var trip = MarkerSnapshots.of(reply, REQUESTED_AT).trips().getFirst();

        assertNull(trip.routeId());
        assertNull(trip.routeShortName());
        assertNull(trip.routeType(), "an unset route type is not a tram");
        assertNull(trip.tripId());
        assertNull(trip.stopName());
        assertNull(trip.delaySeconds(), "an unset delay is not on time");
        assertNull(trip.reachedAt());
    }

    @Test
    void treatsAnEpochZeroReachedAtAsAbsent() {
        var reply = TripMarkersReply.newBuilder()
                .addItems(TripMarker.newBuilder()
                        .setLat(52.5)
                        .setLon(13.4)
                        .setReachedAt(Timestamp.getDefaultInstance()))
                .build();

        assertNull(
                MarkerSnapshots.of(reply, REQUESTED_AT).trips().getFirst().reachedAt(),
                "1970-01-01 is a protobuf default, not an arrival");
    }

    @Test
    void datesASnapshotWithoutAComputationTimeAtTheRequestTime() {
        var reply = TripMarkersReply.newBuilder().build();

        assertEquals(
                REQUESTED_AT,
                MarkerSnapshots.of(reply, REQUESTED_AT).computedAt(),
                "a reply that does not say when it was computed must not look immediately stale");
    }

    @Test
    void keepsTheReplyOrderSoTheMapKeepsItsMarkerOrder() {
        var reply = TripMarkersReply.newBuilder()
                .addItems(TripMarker.newBuilder().setLat(1).setLon(1).setTripUpdateId(1))
                .addItems(TripMarker.newBuilder().setLat(2).setLon(2).setTripUpdateId(2))
                .build();

        var trips = MarkerSnapshots.of(reply, REQUESTED_AT).trips();

        assertEquals(2, trips.size());
        assertEquals(1, trips.get(0).tripUpdateId());
        assertEquals(2, trips.get(1).tripUpdateId());
    }

    private static Timestamp at(String instant) {
        return Timestamp.newBuilder()
                .setSeconds(Instant.parse(instant).getEpochSecond())
                .build();
    }
}
