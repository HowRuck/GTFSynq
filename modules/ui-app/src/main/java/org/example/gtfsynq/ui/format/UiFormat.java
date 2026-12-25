package org.example.gtfsynq.ui.format;

import com.google.protobuf.Timestamp;
import com.vaadin.flow.component.UI;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.Arrays;
import java.util.Locale;
import org.example.gtfsynq.ui.data.StopRow.StopEvent;
import org.jspecify.annotations.Nullable;

/// Presentation helpers shared by the table columns and the stat cards.
public final class UiFormat {

    /// Placeholder for a value the feed does not provide.
    public static final String NOT_AVAILABLE = "N/A";

    /// Longest identifier shown in a grid cell; feed ids such as {@code
    /// BRA:ServiceJourney:6228_260630061449169_1060} would otherwise stretch their column across the
    /// table.
    private static final int MAX_ID_LENGTH = 32;

    private static final DateTimeFormatter DATE_TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    private static final DateTimeFormatter TIME_OF_DAY = DateTimeFormatter.ofPattern("HH:mm:ss");

    /// Fallback for timestamps rendered outside a browser request: Central European time, the region
    /// the feeds cover. {@code Europe/Berlin} is used rather than the fixed {@code CEST} offset so
    /// the value follows the CET/CEST switch instead of drifting an hour in winter.
    private static final ZoneId FALLBACK_ZONE = ZoneId.of("Europe/Berlin");

    private static final String[] BYTE_UNITS = {"B", "KiB", "MiB", "GiB", "TiB"};

    private UiFormat() {}

    /// Time zone used for every rendered timestamp: the user's own, as reported by the browser in
    /// the extended client details Vaadin collects during UI initialization.
    ///
    /// Falls back to {@link #FALLBACK_ZONE} when there is no current UI (background work, tests)
    /// or when the browser has not reported a zone yet, so a cell never renders in the JVM default
    /// zone, which is UTC in the container.
    public static ZoneId displayZone() {
        var ui = UI.getCurrent();
        if (ui == null) {
            return FALLBACK_ZONE;
        }
        var details = ui.getPage().getExtendedClientDetails();
        // Before the browser reports its details the placeholder carries no zone id and a zero
        // offset, which getZoneId() would resolve to UTC.
        if (details.getTimeZoneId() == null && details.getTimezoneOffset() == 0) {
            return FALLBACK_ZONE;
        }
        return details.getZoneId();
    }

    public static String dateTime(@Nullable Timestamp value) {
        if (!isSet(value)) {
            return NOT_AVAILABLE;
        }
        return DATE_TIME.format(instant(value).atZone(displayZone()));
    }

    /// Date and time for an instant the console already holds as a value, in the display zone; a
    /// missing instant reads as "n/a".
    public static String dateTime(@Nullable Instant value) {
        if (value == null) {
            return NOT_AVAILABLE;
        }
        return DATE_TIME.format(value.atZone(displayZone()));
    }

    /// Time of day for an instant; stop times share the service date and do not repeat it.
    public static String time(@Nullable Instant value) {
        if (value == null) {
            return NOT_AVAILABLE;
        }
        return TIME_OF_DAY.format(value.atZone(displayZone()));
    }

    /// The clock time of one stop event: the live prediction, the scheduled time shifted by the
    /// feed's delay, or the bare scheduled time.
    ///
    /// Many feeds only send delays; deriving the clock time keeps the row useful for them, and a
    /// stop the feed never updated falls back to the static schedule, which is what the merged
    /// live-trip view shows.
    public static String eventTime(StopEvent event) {
        var time = event.time();
        return time == null ? NOT_AVAILABLE : time(time);
    }

    /// Delay formatted as {@code +minutes:seconds}; the sign shows early and late events.
    public static String delay(@Nullable Integer seconds) {
        if (seconds == null) {
            return NOT_AVAILABLE;
        }
        var absolute = Math.abs((long) seconds);
        return String.format(Locale.ROOT, "%s%d:%02d", seconds < 0 ? "-" : "+", absolute / 60, absolute % 60);
    }

    private static boolean isSet(@Nullable Timestamp value) {
        return value != null && !(value.getSeconds() == 0 && value.getNanos() == 0);
    }

    public static Instant instant(Timestamp value) {
        return Instant.ofEpochSecond(value.getSeconds(), value.getNanos());
    }

    public static String text(@Nullable String value) {
        return value == null || value.isBlank() ? NOT_AVAILABLE : value;
    }

    /// A feed's country as {@code Germany (DE)}: the ISO 3166-1 alpha-2 code with its display
    /// name in the UI's locale (the JVM default outside a browser request, as in tests).
    /// Unknown codes and absent values fall back to the bare code and {@link #NOT_AVAILABLE}
    /// respectively.
    public static String country(@Nullable String code) {
        if (code == null || code.isBlank()) {
            return NOT_AVAILABLE;
        }
        var ui = UI.getCurrent();
        var locale = ui == null ? Locale.getDefault() : ui.getLocale();
        var name = Locale.of("", code).getDisplayCountry(locale);
        return name.isBlank() || name.equals(code) ? code : name + " (" + code + ")";
    }

    /// GTFS times may exceed 24:00:00, so only the first 8 characters are shown.
    public static String time(@Nullable String value) {
        if (value == null || value.isBlank()) {
            return NOT_AVAILABLE;
        }
        return value.length() > 8 ? value.substring(0, 8) : value;
    }

    public static String bytes(long value) {
        double size = value;
        var unit = 0;
        while (size >= 1024 && unit < BYTE_UNITS.length - 1) {
            size /= 1024;
            unit++;
        }
        return (unit == 0 ? String.format(Locale.ROOT, "%.0f", size) : String.format(Locale.ROOT, "%.1f", size)) + " "
                + BYTE_UNITS[unit];
    }

    public static String shortHash(@Nullable String value) {
        return value == null || value.isBlank()
                ? NOT_AVAILABLE
                : value.substring(0, Math.min(12, value.length())) + "…";
    }

    /// Shortens an identifier to {@link #MAX_ID_LENGTH} characters so one long id cannot widen its
    /// column, marking the cut with an ellipsis. Callers keep the full value in the cell tooltip.
    public static String elideId(@Nullable String value) {
        return elide(value, MAX_ID_LENGTH);
    }

    /// Shortens text to {@code maxLength} characters, marking the cut with an ellipsis.
    ///
    /// @param value text to shorten
    /// @param maxLength longest acceptable value, at least 2
    /// @return the value unchanged when short enough, otherwise its head plus {@code …}
    public static String elide(@Nullable String value, int maxLength) {
        if (value == null || value.isBlank()) {
            return NOT_AVAILABLE;
        }
        if (value.length() <= maxLength) {
            return value;
        }
        return value.substring(0, maxLength - 1) + "…";
    }

    public static String coordinate(double value) {
        return String.format(Locale.ROOT, "%.5f", value);
    }

    public static String count(long value) {
        return String.format(Locale.ROOT, "%,d", value);
    }

    /// Short label that tells several realtime endpoints of one feed apart, derived from the URL
    /// path: the last segment, or its parent directory when the last segment is a file name, so
    /// `https://opendata.samtrafiken.se/gtfs-rt-sweden/sl/TripUpdatesSweden.pb` reads as `sl`.
    /// Null when the URL is missing or has no path segment to name.
    public static @Nullable String endpointLabel(@Nullable String url) {
        if (url == null || url.isBlank()) {
            return null;
        }
        var path = url;
        var scheme = path.indexOf("://");
        if (scheme >= 0) {
            path = path.substring(scheme + 3);
        }
        var query = path.indexOf('?');
        var fragment = path.indexOf('#');
        var cut = query < 0 ? fragment : fragment < 0 ? query : Math.min(query, fragment);
        if (cut >= 0) {
            path = path.substring(0, cut);
        }
        var host = path.indexOf('/');
        path = host < 0 ? "" : path.substring(host);
        var segments = Arrays.stream(path.split("/"))
                .filter(segment -> !segment.isEmpty())
                .toList();
        if (segments.isEmpty()) {
            return null;
        }
        var last = segments.getLast();
        var dot = last.lastIndexOf('.');
        if (dot < 0) {
            return last;
        }
        // A file name names the message type, not the endpoint; its parent directory does.
        return segments.size() > 1 ? segments.get(segments.size() - 2) : last.substring(0, dot);
    }
}
