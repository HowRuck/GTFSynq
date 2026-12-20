package org.example.gtfsynq.ui.format;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import com.google.protobuf.Timestamp;
import com.vaadin.flow.component.UI;
import com.vaadin.flow.component.page.ExtendedClientDetails;
import java.time.Instant;
import java.time.ZoneId;
import org.example.gtfsynq.ui.data.StopRow.StopEvent;
import org.junit.jupiter.api.Test;

class UiFormatTest {

    @Test
    void elidesIdsLongerThanTheColumnLimit() {
        var longId = "BRA:ServiceJourney:6228_260630061449169_1060";

        var elided = UiFormat.elideId(longId);

        assertEquals(32, elided.length());
        assertEquals("BRA:ServiceJourney:6228_2606300…", elided);
    }

    @Test
    void keepsShortIdentifiersAndUnsetValues() {
        assertEquals("62_1060", UiFormat.elideId("62_1060"));
        assertEquals("N/A", UiFormat.elideId(null));
        assertEquals("N/A", UiFormat.elideId(" "));
    }

    @Test
    void elidesTextToTheRequestedLength() {
        assertEquals("OCESN…", UiFormat.elide("OCESN96514F1187_F:TER", 6));
        assertEquals("K1+", UiFormat.elide("K1+", 6));
        assertEquals("N/A", UiFormat.elide(null, 6));
    }

    @Test
    void rendersTimestampsInCentralEuropeanSummerTime() {
        assertEquals("2026-07-01 12:00:00", UiFormat.dateTime(timestamp("2026-07-01T10:00:00Z")));
        assertEquals("12:00:00", UiFormat.time(Instant.parse("2026-07-01T10:00:00Z")));
    }

    @Test
    void followsTheDaylightSavingSwitchToCentralEuropeanTime() {
        assertEquals("2026-01-15 11:00:00", UiFormat.dateTime(timestamp("2026-01-15T10:00:00Z")));
    }

    @Test
    void derivesEventTimesInCentralEuropeanSummerTime() {
        var scheduled = Instant.parse("2026-07-01T10:00:00Z");

        assertEquals("12:02:00", UiFormat.eventTime(new StopEvent(null, scheduled, 120)), "a delay-only feed");
        assertEquals("12:00:00", UiFormat.eventTime(new StopEvent(null, scheduled, null)), "schedule-only rows");
        assertEquals(
                "12:05:00",
                UiFormat.eventTime(new StopEvent(Instant.parse("2026-07-01T10:05:00Z"), scheduled, 120)),
                "a prediction wins over the shifted schedule");
        assertEquals("N/A", UiFormat.eventTime(new StopEvent(null, null, null)), "a stop with no time");
    }

    @Test
    void usesTheTimeZoneReportedByTheBrowser() {
        var ui = new UI();
        UI.setCurrent(ui);
        try {
            var details = new ExtendedClientDetails(
                    ui,
                    null,
                    null,
                    null,
                    null,
                    null,
                    null,
                    "-240",
                    "-300",
                    "60",
                    "true",
                    "America/New_York",
                    null,
                    null,
                    null,
                    null,
                    null,
                    null,
                    null);
            ui.getInternals().setExtendedClientDetails(details);

            assertEquals(ZoneId.of("America/New_York"), UiFormat.displayZone());
            assertEquals("2026-07-01 06:00:00", UiFormat.dateTime(timestamp("2026-07-01T10:00:00Z")));
        } finally {
            UI.setCurrent(null);
        }
    }

    @Test
    void fallsBackToCentralEuropeanTimeWithoutABrowser() {
        UI.setCurrent(null);

        assertEquals(ZoneId.of("Europe/Berlin"), UiFormat.displayZone());
    }

    @Test
    void namesARealtimeEndpointAfterItsUrlPath() {
        assertEquals(
                "sl", UiFormat.endpointLabel("https://opendata.samtrafiken.se/gtfs-rt-sweden/sl/TripUpdatesSweden.pb"));
        assertEquals("trip-updates", UiFormat.endpointLabel("https://api.entur.io/realtime/v1/gtfs-rt/trip-updates"));
        assertEquals("hsl", UiFormat.endpointLabel("https://realtime.hsl.fi/realtime/trip-updates/v2/hsl"));
    }

    @Test
    void namesAFileEndpointAfterItsParentDirectory() {
        assertEquals("polish_trains", UiFormat.endpointLabel("https://mkuran.pl/gtfs/polish_trains/updates.pb"));
        assertEquals("realtime-free", UiFormat.endpointLabel("https://realtime.gtfs.de/realtime-free.pb"));
    }

    @Test
    void endpointLabelIgnoresTheQueryAndMissingUrls() {
        assertEquals(
                "sl",
                UiFormat.endpointLabel(
                        "https://opendata.samtrafiken.se/gtfs-rt-sweden/sl/TripUpdatesSweden.pb?key=secret"));
        assertNull(UiFormat.endpointLabel(null));
        assertNull(UiFormat.endpointLabel(" "));
        assertNull(UiFormat.endpointLabel("https://realtime.gtfs.de"));
    }

    private static Timestamp timestamp(String instant) {
        return Timestamp.newBuilder()
                .setSeconds(Instant.parse(instant).getEpochSecond())
                .build();
    }
}
