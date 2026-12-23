package org.example.gtfsynq.ui.client;

import static org.assertj.core.api.Assertions.*;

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

        assertThat(snapshot.computedAt()).isEqualTo(Instant.parse("2026-12-12T08:59:00Z"));
        var trip = snapshot.trips().getFirst();
        assertThat(trip.latitude()).isEqualTo(52.5);
        assertThat(trip.longitude()).isEqualTo(13.4);
        assertThat(trip.routeId()).isEqualTo("route-1");
        assertThat(trip.routeShortName()).isEqualTo("10");
        assertThat(trip.routeType()).isEqualTo(3);
        assertThat(trip.tripId()).isEqualTo("trip-1");
        assertThat(trip.tripShortName()).isEqualTo("Trip 1");
        assertThat(trip.stopName()).isEqualTo("Central Station");
        assertThat(trip.delaySeconds()).isEqualTo(120);
        assertThat(trip.reachedAt()).isEqualTo(Instant.parse("2026-12-12T08:55:00Z"));
        assertThat(trip.tripUpdateId()).isEqualTo(7);
    }

    @Test
    void mapsAMarkerWithoutPublishedLabelsToAbsentValues() {
        var reply = TripMarkersReply.newBuilder()
                .addItems(TripMarker.newBuilder().setLat(52.5).setLon(13.4).setTripUpdateId(7))
                .build();

        var trip = MarkerSnapshots.of(reply, REQUESTED_AT).trips().getFirst();

        assertThat(trip.routeId()).isNull();
        assertThat(trip.routeShortName()).isNull();
        assertThat(trip.routeType()).as("an unset route type is not a tram").isNull();
        assertThat(trip.tripId()).isNull();
        assertThat(trip.stopName()).isNull();
        assertThat(trip.delaySeconds()).as("an unset delay is not on time").isNull();
        assertThat(trip.reachedAt()).isNull();
    }

    @Test
    void treatsAnEpochZeroReachedAtAsAbsent() {
        var reply = TripMarkersReply.newBuilder()
                .addItems(
                        TripMarker.newBuilder().setLat(52.5).setLon(13.4).setReachedAt(Timestamp.getDefaultInstance()))
                .build();

        assertThat(MarkerSnapshots.of(reply, REQUESTED_AT).trips().getFirst().reachedAt())
                .as("1970-01-01 is a protobuf default, not an arrival")
                .isNull();
    }

    @Test
    void datesASnapshotWithoutAComputationTimeAtTheRequestTime() {
        var reply = TripMarkersReply.newBuilder().build();

        assertThat(MarkerSnapshots.of(reply, REQUESTED_AT).computedAt())
                .as("a reply that does not say when it was computed must not look immediately stale")
                .isEqualTo(REQUESTED_AT);
    }

    @Test
    void keepsTheReplyOrderSoTheMapKeepsItsMarkerOrder() {
        var reply = TripMarkersReply.newBuilder()
                .addItems(TripMarker.newBuilder().setLat(1).setLon(1).setTripUpdateId(1))
                .addItems(TripMarker.newBuilder().setLat(2).setLon(2).setTripUpdateId(2))
                .build();

        var trips = MarkerSnapshots.of(reply, REQUESTED_AT).trips();

        assertThat(trips.size()).isEqualTo(2);
        assertThat(trips.get(0).tripUpdateId()).isEqualTo(1);
        assertThat(trips.get(1).tripUpdateId()).isEqualTo(2);
    }

    private static Timestamp at(String instant) {
        return Timestamp.newBuilder()
                .setSeconds(Instant.parse(instant).getEpochSecond())
                .build();
    }
}
