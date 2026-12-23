package org.example.gtfsynq.store.adapter.outbound.database;

import static org.assertj.core.api.Assertions.*;

import java.util.ArrayList;
import java.util.List;
import org.example.gtfsynq.shared.validation.GtfsStaticRows.StopTimeRow;
import org.junit.jupiter.api.Test;

class StopTimeCopyEncoderTest {

    @Test
    void quotesStringsAndLeavesNullsAsUnquotedEmptyFields() {
        var out = new StringBuilder();

        StopTimeCopyEncoder.appendRow(out, "gtfs-de", row("1", "stop-1", null));

        var fields = parse(out.toString());
        assertThat(fields.size()).isEqualTo(23);
        assertThat(fields.get(0)).isEqualTo("gtfs-de");
        assertThat(fields.get(1)).isEqualTo("trip-1");
        assertThat(fields.get(2)).isEqualTo("1");
        assertThat(fields.get(3)).isEqualTo("stop-1");
        assertThat(fields.get(4)).isEqualTo("20:44:00");
        assertThat(fields.get(5)).isEqualTo("0");
        assertThat(fields.get(6)).as("a missing departure time is NULL").isEqualTo("");
        assertThat(fields.get(7)).isEqualTo("");
        assertThat(fields.get(8)).as("a missing pickup type is NULL").isEqualTo("");
    }

    @Test
    void splitsGtfsTimesPastMidnightIntoTimeAndOverflowDays() {
        var out = new StringBuilder();

        StopTimeCopyEncoder.appendRow(out, "feed", row("1", "A", "25:10:05"));

        var fields = parse(out.toString());
        assertThat(fields.get(4)).isEqualTo("20:44:00");
        assertThat(fields.get(5)).isEqualTo("0");
        assertThat(fields.get(6)).isEqualTo("01:10:05");
        assertThat(fields.get(7)).isEqualTo("1");
    }

    @Test
    void escapesQuotesAndCommasInNames() {
        var out = new StringBuilder();
        var stopId = "He said \"hi\", once";

        StopTimeCopyEncoder.appendRow(out, "feed", row("1", stopId, null));

        var fields = parse(out.toString());
        assertThat(fields.size()).isEqualTo(23);
        assertThat(fields.get(3)).isEqualTo(stopId);
    }

    @Test
    void rejectsAMissingStopSequence() {
        assertThatThrownBy(() -> StopTimeCopyEncoder.appendRow(new StringBuilder(), "feed", row(null, "A", null)))
                .isInstanceOf(IllegalArgumentException.class);
    }

    /// Minimal CSV parser for the COPY dialect: quoted fields, doubled quotes, unquoted empty = null.
    private static List<String> parse(String line) {
        var fields = new ArrayList<String>();
        var field = new StringBuilder();
        var quoted = false;
        for (var i = 0; i < line.length(); i++) {
            var c = line.charAt(i);
            if (quoted) {
                if (c == '"') {
                    if (i + 1 < line.length() && line.charAt(i + 1) == '"') {
                        field.append('"');
                        i++;
                    } else {
                        quoted = false;
                    }
                } else {
                    field.append(c);
                }
            } else if (c == '"') {
                quoted = true;
            } else if (c == ',') {
                fields.add(field.toString());
                field.setLength(0);
            } else if (c != '\n') {
                field.append(c);
            }
        }
        fields.add(field.toString());
        return fields;
    }

    private static StopTimeRow row(String sequence, String stopId, String departure) {
        return new StopTimeRow(
                "trip-1",
                "20:44:00",
                departure,
                stopId,
                sequence,
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                null);
    }
}
