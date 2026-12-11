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
import org.example.gtfsynq.shared.protocol.query.TripMarker;

/// Builds the map's marker payload from a raw live-trip snapshot.
///
/// The payload is built off the UI thread, so the translated strings it needs are captured up front
/// in {@link MarkerTexts} instead of being read from the bundle here.
public final class MarkerPresentation {

    /// The translated strings the marker payload needs, captured on the UI thread so the background
    /// load can build the whole payload without touching the UI.
    ///
    /// @param routeTypeLabels GTFS route type to its translated label
    /// @param delayPattern MessageFormat pattern for the popup's delay text, with {0} for the seconds
    public record MarkerTexts(Map<Integer, String> routeTypeLabels, String delayPattern) {}

    private MarkerPresentation() {}

    /// One marker per trip that has coordinates for the most advanced stop it has reached.
    ///
    /// Trips that reached the same stop would otherwise share one exact coordinate and render as
    /// one dot at high zoom, even though the cluster counted them separately. Co-located markers are
    /// spread over a few metres — a few pixels at street zoom — so the cluster count matches the
    /// markers a user can actually see and click.
    public static List<LiveMap.Marker> markers(List<TripMarker> markers, MarkerTexts texts) {
        var byPosition = new LinkedHashMap<Position, List<TripMarker>>();
        for (var marker : markers) {
            if (!Double.isFinite(marker.getLat()) || !Double.isFinite(marker.getLon())) {
                continue;
            }
            byPosition
                    .computeIfAbsent(new Position(marker.getLat(), marker.getLon()), position -> new ArrayList<>())
                    .add(marker);
        }

        var result = new ArrayList<LiveMap.Marker>(markers.size());
        var now = Instant.now();
        for (var group : byPosition.values()) {
            // A stable order keeps each trip in the same slot from one poll to the next.
            group.sort(Comparator.comparing(MarkerPresentation::tripKey));
            for (var index = 0; index < group.size(); index++) {
                var update = group.get(index);
                var offset = group.size() == 1 ? Spread.NONE : spread(index, group.size(), update.getLat());
                marker(update, update.getLat() + offset.lat(), update.getLon() + offset.lon(), now, texts)
                        .ifPresent(result::add);
            }
        }
        return result;
    }

    /// Stable identity used to order co-located markers.
    private static String tripKey(TripMarker marker) {
        var trip = marker.hasTripId() ? marker.getTripId() : "";
        var route = marker.hasRouteId() ? marker.getRouteId() : "";
        return trip + '|' + route;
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
    public static Optional<LiveMap.Marker> marker(TripMarker update, MarkerTexts texts) {
        return marker(update, update.getLat(), update.getLon(), Instant.now(), texts);
    }

    private static Optional<LiveMap.Marker> marker(
            TripMarker update, double lat, double lon, Instant now, MarkerTexts texts) {
        if (!Double.isFinite(lat) || !Double.isFinite(lon)) {
            return Optional.empty();
        }
        var label = join(route(update, texts.routeTypeLabels()), trip(update));
        var detail = join(
                update.hasStopName() ? update.getStopName() : null,
                update.hasDelaySeconds() ? formatDelay(texts.delayPattern(), delay(update.getDelaySeconds())) : null);
        Integer reachedMinutesAgo = null;
        if (update.hasReachedAt()) {
            var reachedAt = Instant.ofEpochSecond(
                    update.getReachedAt().getSeconds(), update.getReachedAt().getNanos());
            reachedMinutesAgo =
                    (int) Math.max(0, Duration.between(reachedAt, now).toMinutes());
        }
        return Optional.of(new LiveMap.Marker(
                lat,
                lon,
                label,
                detail,
                update.hasDelaySeconds() ? update.getDelaySeconds() : null,
                reachedMinutesAgo,
                update.getTripUpdateId(),
                update.hasRouteType() ? update.getRouteType() : null));
    }

    /// Route part of the label: the route type names the mode, then the short name or id.
    private static String route(TripMarker update, Map<Integer, String> routeTypeLabels) {
        var route = update.hasRouteShortName()
                ? update.getRouteShortName()
                : update.hasRouteId() ? update.getRouteId() : "";
        if (route.isEmpty() || !update.hasRouteType()) {
            return route;
        }
        // Extended route types have no label in the bundle and fall back to the numeric code.
        var label = routeTypeLabels.getOrDefault(update.getRouteType(), String.valueOf(update.getRouteType()));
        return label + " " + route;
    }

    private static String trip(TripMarker update) {
        if (update.hasTripShortName()) {
            return update.getTripShortName();
        }
        return update.hasTripId() ? update.getTripId() : "";
    }

    private static String join(String first, String second) {
        var left = first == null ? "" : first;
        var right = second == null ? "" : second;
        if (left.isEmpty()) {
            return right;
        }
        return right.isEmpty() ? left : left + " · " + right;
    }

    private static String delay(int seconds) {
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
