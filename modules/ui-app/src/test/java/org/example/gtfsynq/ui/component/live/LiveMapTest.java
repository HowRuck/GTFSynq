package org.example.gtfsynq.ui.component.live;

import static org.assertj.core.api.Assertions.*;

import java.util.List;
import org.junit.jupiter.api.Test;

/// The marker JSON is written by hand to keep the pushed payload compact, so its escaping, its tuple
/// shape and the dropping of unusable coordinates are worth pinning down.
class LiveMapTest {

    @Test
    void writesOneTuplePerMarker() {
        var json = LiveMap.json(List.of(new LiveMap.Marker(52.5, 13.4, "10 · Trip 1", "Central", 120, 5, 42, 3)));

        assertThat(json).isEqualTo("[[52.5,13.4,\"10 · Trip 1\",\"Central\",120,5,\"42\",3]]");
    }

    @Test
    void writesTripUpdateIdAsAStringToSurviveJavaScriptNumbers() {
        var id = 8602430676343853057L;
        var json = LiveMap.json(List.of(new LiveMap.Marker(52.5, 13.4, "10 · Trip 1", "Central", 120, 5, id, 3)));

        assertThat(json).isEqualTo("[[52.5,13.4,\"10 · Trip 1\",\"Central\",120,5,\"" + id + "\",3]]");
    }

    @Test
    void writesAnAbsentRouteTypeAsNull() {
        var json = LiveMap.json(List.of(new LiveMap.Marker(52.5, 13.4, "10 · Trip 1", "Central", 120, 5, 42, null)));

        assertThat(json).isEqualTo("[[52.5,13.4,\"10 · Trip 1\",\"Central\",120,5,\"42\",null]]");
    }

    @Test
    void roundsCoordinatesWithoutLosingMapPrecision() {
        var json = LiveMap.json(
                List.of(new LiveMap.Marker(52.12345678, 13.98765432, "10 · Trip 1", "Central", null, null, 42, 3)));

        assertThat(json).isEqualTo("[[52.123457,13.987654,\"10 · Trip 1\",\"Central\",null,null,\"42\",3]]");
    }

    @Test
    void escapesQuotesAndControlCharacters() {
        var json = LiveMap.json(List.of(new LiveMap.Marker(1, 2, "a\"b", "line\nbreak", null, null, 42, 3)));

        assertThat(json.contains("\"a\"b\""))
                .as("an unescaped quote would break the JSON array")
                .isFalse();
        assertThat(json).isEqualTo("[[1.0,2.0,\"a\\\"b\",\"line\\nbreak\",null,null,\"42\",3]]");
    }

    @Test
    void dropsMarkersWithoutFiniteCoordinates() {
        var json = LiveMap.json(List.of(
                new LiveMap.Marker(Double.NaN, 13.4, "nan", "detail", null, null, 1, 3),
                new LiveMap.Marker(52.5, Double.POSITIVE_INFINITY, "infinite", "detail", null, null, 2, 3)));

        assertThat(json)
                .as("MapLibre cannot render, and JSON cannot express, non-finite coordinates")
                .isEqualTo("[]");
    }

    @Test
    void exposesTheOpenTripLabel() {
        var map = new LiveMap();

        map.setOpenTripText("Open trip");

        assertThat(map.getElement().getProperty("openTripText")).isEqualTo("Open trip");
    }

    @Test
    void exposesTheTransportOverlayProperties() {
        var map = new LiveMap();

        map.setTransportOverlay("https://tile.example/{z}/{x}/{y}.png", 0.4);

        assertThat(map.getElement().getProperty("transportOverlayUrl"))
                .isEqualTo("https://tile.example/{z}/{x}/{y}.png");
        assertThat(Double.parseDouble(String.valueOf(map.getElement().getProperty("transportOverlayOpacity"))))
                .isCloseTo(0.4, within(1e-9));
    }
}
