package org.example.gtfsynq.ui.component.live;

import java.text.MessageFormat;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.example.gtfsynq.ui.data.TripPosition;

/// Builds the map's marker payload from the live trips that have a position.
///
/// The payload is built off the UI thread, so the translated strings it needs are captured up front
/// in {@link MarkerTexts} instead of being read from the bundle here.
public final class MarkerPresentation {

    /// The translated strings the marker payload needs, captured on the UI thread so the background
    /// load can build the whole payload without touching the UI.
    ///
    /// @param routeTypeLabels GTFS route type to its translated label
    /// @param delayPattern MessageFormat pattern for the popup's delay text, with {0} for the seconds
    public record MarkerTexts(Map<Integer, String> routeTypeLabels, String delayPattern) {

        /// Copies the labels so a caller cannot change the texts through its map.
        public MarkerTexts {
            routeTypeLabels = Map.copyOf(routeTypeLabels);
        }
    }

    private MarkerPresentation() {}

    /// One marker per trip that has coordinates for the most advanced stop it has reached.
    ///
    /// Trips that reached the same stop would otherwise share one exact coordinate and render as
    /// one dot at high zoom, even though the cluster counted them separately. Co-located markers are
    /// spread over a few metres — a few pixels at street zoom — so the cluster count matches the
    /// markers a user can actually see and click.
    public static List<LiveMap.Marker> markers(List<TripPosition> trips, MarkerTexts texts) {
        var byPosition = new LinkedHashMap<Position, List<TripPosition>>();
        for (var trip : trips) {
            if (!Double.isFinite(trip.latitude()) || !Double.isFinite(trip.longitude())) {
                continue;
            }
            byPosition
                    .computeIfAbsent(new Position(trip.latitude(), trip.longitude()), position -> new ArrayList<>())
                    .add(trip);
        }

        var result = new ArrayList<LiveMap.Marker>(trips.size());
        var now = Instant.now();
        for (var group : byPosition.values()) {
            // A stable order keeps each trip in the same slot from one poll to the next.
            group.sort(Comparator.comparing(MarkerPresentation::tripKey));
            for (var index = 0; index < group.size(); index++) {
                var trip = group.get(index);
                var offset = group.size() == 1 ? Spread.NONE : spread(index, group.size(), trip.latitude());
                marker(trip, trip.latitude() + offset.lat(), trip.longitude() + offset.lon(), now, texts)
                        .ifPresent(result::add);
            }
        }
        return result;
    }

    /// Stable identity used to order co-located markers.
    private static String tripKey(TripPosition trip) {
        var tripId = trip.tripId() != null ? trip.tripId() : "";
        var route = trip.routeId() != null ? trip.routeId() : "";
        return tripId + '|' + route;
    }

    /// Places the {@code index}-th of {@code count} co-located markers on a small ring. Twelve fit on
    /// the first ring; a busy terminal uses further rings instead of one crowded circle.
    private static Spread spread(int index, int count, double latitude) {
        var perRing = 12;
        var ring = index / perRing;
        var slot = index % perRing;
        var ringCount = Math.min(count - ring * perRing, perRing);
        var angle = 2 * Math.PI * slot / ringCount;
        var metres = 6.0 + ring * 5.0;
        var lat = metres * Math.sin(angle) / 111_320.0;
        var lon = metres * Math.cos(angle) / (111_320.0 * Math.cos(Math.toRadians(latitude)));
        return new Spread(lat, lon);
    }

    /// Same as {@link #markers(List, MarkerTexts)}, for one trip, with the translated strings
    /// supplied by the caller.
    public static Optional<LiveMap.Marker> marker(TripPosition trip, MarkerTexts texts) {
        return marker(trip, trip.latitude(), trip.longitude(), Instant.now(), texts);
    }

    private static Optional<LiveMap.Marker> marker(
            TripPosition trip, double lat, double lon, Instant now, MarkerTexts texts) {
        if (!Double.isFinite(lat) || !Double.isFinite(lon)) {
            return Optional.empty();
        }
        var label = join(routeLabel(trip, texts.routeTypeLabels()), tripLabel(trip));
        var delay = trip.delaySeconds() == null
                ? null
                : formatDelay(texts.delayPattern(), signedDelay(trip.delaySeconds()));
        var detail = join(trip.stopName(), delay);
        Integer reachedMinutesAgo = null;
        if (trip.reachedAt() != null) {
            reachedMinutesAgo =
                    (int) Math.max(0, Duration.between(trip.reachedAt(), now).toMinutes());
        }
        return Optional.of(new LiveMap.Marker(
                lat,
                lon,
                label,
                detail,
                trip.delaySeconds(),
                reachedMinutesAgo,
                trip.tripUpdateId(),
                trip.routeType()));
    }

    /// Route part of the label: the route type names the mode, then the short name or id.
    private static String routeLabel(TripPosition trip, Map<Integer, String> routeTypeLabels) {
        var route =
                trip.routeShortName() != null ? trip.routeShortName() : trip.routeId() != null ? trip.routeId() : "";
        if (route.isEmpty() || trip.routeType() == null) {
            return route;
        }
        // Extended route types have no label in the bundle and fall back to the numeric code.
        var label = routeTypeLabels.getOrDefault(trip.routeType(), String.valueOf(trip.routeType()));
        return label + " " + route;
    }

    private static String tripLabel(TripPosition trip) {
        if (trip.tripShortName() != null) {
            return trip.tripShortName();
        }
        return trip.tripId() != null ? trip.tripId() : "";
    }

    private static String join(String first, String second) {
        var left = first == null ? "" : first;
        var right = second == null ? "" : second;
        if (left.isEmpty()) {
            return right;
        }
        return right.isEmpty() ? left : left + " · " + right;
    }

    /// The delay as the popup shows it: {@code 0} stays unsigned, everything else carries its sign.
    private static String signedDelay(int seconds) {
        return seconds == 0 ? "0" : "%+d".formatted(seconds);
    }

    /// Formats the delay into the popup pattern off the UI thread. A bundle pattern carries {0}; the
    /// no-provider fallback ("!{key}!") does not and is returned as-is, exactly as getTranslation
    /// would return it.
    private static String formatDelay(String pattern, String delay) {
        return pattern.contains("{0}") ? MessageFormat.format(pattern, delay) : pattern;
    }

    private record Position(double lat, double lon) {}

    private record Spread(double lat, double lon) {
        private static final Spread NONE = new Spread(0, 0);
    }
}
