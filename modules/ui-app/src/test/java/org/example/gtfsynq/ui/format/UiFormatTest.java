package org.example.gtfsynq.ui.format;

import static org.assertj.core.api.Assertions.*;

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

        assertThat(elided.length()).isEqualTo(32);
        assertThat(elided).isEqualTo("BRA:ServiceJourney:6228_2606300…");
    }

    @Test
    void keepsShortIdentifiersAndUnsetValues() {
        assertThat(UiFormat.elideId("62_1060")).isEqualTo("62_1060");
        assertThat(UiFormat.elideId(null)).isEqualTo("N/A");
        assertThat(UiFormat.elideId(" ")).isEqualTo("N/A");
    }

    @Test
    void elidesTextToTheRequestedLength() {
        assertThat(UiFormat.elide("OCESN96514F1187_F:TER", 6)).isEqualTo("OCESN…");
        assertThat(UiFormat.elide("K1+", 6)).isEqualTo("K1+");
        assertThat(UiFormat.elide(null, 6)).isEqualTo("N/A");
    }

    @Test
    void rendersTimestampsInCentralEuropeanSummerTime() {
        assertThat(UiFormat.dateTime(timestamp("2026-07-01T10:00:00Z"))).isEqualTo("2026-07-01 12:00:00");
        assertThat(UiFormat.time(Instant.parse("2026-07-01T10:00:00Z"))).isEqualTo("12:00:00");
    }

    @Test
    void followsTheDaylightSavingSwitchToCentralEuropeanTime() {
        assertThat(UiFormat.dateTime(timestamp("2026-01-15T10:00:00Z"))).isEqualTo("2026-01-15 11:00:00");
    }

    @Test
    void derivesEventTimesInCentralEuropeanSummerTime() {
        var scheduled = Instant.parse("2026-07-01T10:00:00Z");

        assertThat(UiFormat.eventTime(new StopEvent(null, scheduled, 120)))
                .as("a delay-only feed")
                .isEqualTo("12:02:00");
        assertThat(UiFormat.eventTime(new StopEvent(null, scheduled, null)))
                .as("schedule-only rows")
                .isEqualTo("12:00:00");
        assertThat(UiFormat.eventTime(new StopEvent(Instant.parse("2026-07-01T10:05:00Z"), scheduled, 120)))
                .as("a prediction wins over the shifted schedule")
                .isEqualTo("12:05:00");
        assertThat(UiFormat.eventTime(new StopEvent(null, null, null)))
                .as("a stop with no time")
                .isEqualTo("N/A");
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

            assertThat(UiFormat.displayZone()).isEqualTo(ZoneId.of("America/New_York"));
            assertThat(UiFormat.dateTime(timestamp("2026-07-01T10:00:00Z"))).isEqualTo("2026-07-01 06:00:00");
        } finally {
            UI.setCurrent(null);
        }
    }

    @Test
    void fallsBackToCentralEuropeanTimeWithoutABrowser() {
        UI.setCurrent(null);

        assertThat(UiFormat.displayZone()).isEqualTo(ZoneId.of("Europe/Berlin"));
    }

    @Test
    void namesARealtimeEndpointAfterItsUrlPath() {
        assertThat(UiFormat.endpointLabel("https://opendata.samtrafiken.se/gtfs-rt-sweden/sl/TripUpdatesSweden.pb"))
                .isEqualTo("sl");
        assertThat(UiFormat.endpointLabel("https://api.entur.io/realtime/v1/gtfs-rt/trip-updates"))
                .isEqualTo("trip-updates");
        assertThat(UiFormat.endpointLabel("https://realtime.hsl.fi/realtime/trip-updates/v2/hsl"))
                .isEqualTo("hsl");
    }

    @Test
    void namesAFileEndpointAfterItsParentDirectory() {
        assertThat(UiFormat.endpointLabel("https://mkuran.pl/gtfs/polish_trains/updates.pb"))
                .isEqualTo("polish_trains");
        assertThat(UiFormat.endpointLabel("https://realtime.gtfs.de/realtime-free.pb"))
                .isEqualTo("realtime-free");
    }

    @Test
    void endpointLabelIgnoresTheQueryAndMissingUrls() {
        assertThat(UiFormat.endpointLabel(
                        "https://opendata.samtrafiken.se/gtfs-rt-sweden/sl/TripUpdatesSweden.pb?key=secret"))
                .isEqualTo("sl");
        assertThat(UiFormat.endpointLabel(null)).isNull();
        assertThat(UiFormat.endpointLabel(" ")).isNull();
        assertThat(UiFormat.endpointLabel("https://realtime.gtfs.de")).isNull();
    }

    private static Timestamp timestamp(String instant) {
        return Timestamp.newBuilder()
                .setSeconds(Instant.parse(instant).getEpochSecond())
                .build();
    }
}
