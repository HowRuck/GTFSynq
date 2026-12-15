package org.example.gtfsynq.ui.component.live;

/// Minimal JSON writing shared by the map elements.
///
/// The pushed payloads are a few arrays of numbers and strings, so quoting and rounding them by hand
/// keeps them compact and avoids building a Jackson tree for tens of thousands of markers. The UI
/// module does use Jackson for the metrics chart, but this hot path stays allocation-light.
final class JsonText {

    private JsonText() {}

    /// Six decimals are about 0.1 m, far below what a basemap can show, and noticeably shorter in the
    /// JSON than the full double representation.
    static String coordinate(double value) {
        var rounded = Math.round(value * 1_000_000) / 1_000_000.0;
        return Double.toString(rounded);
    }

    /// Quotes a string for JSON, or writes {@code null}.
    static String quote(String value) {
        if (value == null) {
            return "null";
        }
        var quoted = new StringBuilder(value.length() + 2).append('"');
        for (var index = 0; index < value.length(); index++) {
            var character = value.charAt(index);
            switch (character) {
                case '"' -> quoted.append("\\\"");
                case '\\' -> quoted.append("\\\\");
                case '\n' -> quoted.append("\\n");
                case '\r' -> quoted.append("\\r");
                case '\t' -> quoted.append("\\t");
                default -> {
                    if (character < 0x20) {
                        quoted.append("\\u%04x".formatted((int) character));
                    } else {
                        quoted.append(character);
                    }
                }
            }
        }
        return quoted.append('"').toString();
    }
}
