package org.example.gtfsynq.api.grpc;

import static org.assertj.core.api.Assertions.*;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import org.example.gtfsynq.api.dto.FeedHealthDto;
import org.example.gtfsynq.api.dto.OverviewDto;
import org.example.gtfsynq.api.dto.PageResponse;
import org.example.gtfsynq.api.dto.StaticFeedDto;
import org.example.gtfsynq.api.dto.StationBoardEntryDto;
import org.example.gtfsynq.api.dto.StopClusterDto;
import org.example.gtfsynq.api.dto.StopTimeUpdateDto;
import org.example.gtfsynq.api.dto.TripMarkerDto;
import org.example.gtfsynq.api.dto.TripUpdateDto;
import org.example.gtfsynq.api.dto.ValidationSampleDto;
import org.example.gtfsynq.shared.protocol.PollStatus;
import org.example.gtfsynq.shared.protocol.query.IngestionStage;
import org.junit.jupiter.api.Test;

class GtfsQueryMapperTest {

    @Test
    void mapsStaticDisplayNamesOnTripUpdates() {
        var update = GtfsQueryMapper.tripUpdatesReply(page(tripUpdate("Trip 1", "10", "Central - North")))
                .getItems(0);

        assertThat(update.hasTripShortName()).isTrue();
        assertThat(update.hasRouteShortName()).isTrue();
        assertThat(update.hasRouteLongName()).isTrue();
        assertThat(update.getTripShortName()).isEqualTo("Trip 1");
        assertThat(update.getRouteShortName()).isEqualTo("10");
        assertThat(update.getRouteLongName()).isEqualTo("Central - North");
    }

    @Test
    void mapsRouteTypeOnTripUpdates() {
        var update = GtfsQueryMapper.tripUpdatesReply(page(tripUpdate(null, "Trip 1", "10", "Central - North", 3)))
                .getItems(0);

        assertThat(update.hasRouteType()).isTrue();
        assertThat(update.getRouteType()).isEqualTo(3);
    }

    @Test
    void mapsStopClustersWithOptionalCoordinates() {
        var withCoords = new StopClusterDto("entur-a", "Oslo Sentralstasjon", 59.911, 10.75, "sncf", "b", 2, 3);
        var withoutCoords = new StopClusterDto("ovapi-c", "Bergen", null, null, "ovapi", "c", 1, 1);

        var reply =
                GtfsQueryMapper.stopClustersReply(new PageResponse<>(List.of(withCoords, withoutCoords), 0, 25, 2, 1));

        var first = reply.getItems(0);
        assertThat(first.getStopUid()).isEqualTo("entur-a");
        assertThat(first.getStopName()).isEqualTo("Oslo Sentralstasjon");
        assertThat(first.hasLat()).isTrue();
        assertThat(first.getLat()).isEqualTo(59.911);
        assertThat(first.getCanonicalFeed()).isEqualTo("sncf");
        assertThat(first.getCanonicalStopId()).isEqualTo("b");
        assertThat(first.getFeedCount()).isEqualTo(2);
        assertThat(first.getMemberCount()).isEqualTo(3);
        assertThat(reply.getPage().getTotal()).isEqualTo(2);

        var second = reply.getItems(1);
        assertThat(second.hasLat()).isFalse();
        assertThat(second.hasLon()).isFalse();
    }

    @Test
    void mapsTheLatestStopCoordinatesForTheMap() {
        var update = GtfsQueryMapper.tripUpdatesReply(page(tripUpdateWithPosition(52.52, 13.405, "Central Station")))
                .getItems(0);

        assertThat(update.hasLatestStopLat()).isTrue();
        assertThat(update.hasLatestStopLon()).isTrue();
        assertThat(update.hasLatestStopName()).isTrue();
        assertThat(update.getLatestStopLat()).isEqualTo(52.52);
        assertThat(update.getLatestStopLon()).isEqualTo(13.405);
        assertThat(update.getLatestStopName()).isEqualTo("Central Station");
    }

    @Test
    void leavesTheLatestStopCoordinatesAbsentWithoutAStaticMatch() {
        var update = GtfsQueryMapper.tripUpdatesReply(page(tripUpdate(null, null, null)))
                .getItems(0);

        assertThat(update.hasLatestStopLat())
                .as("a trip without a static stop has no position, and mapper must not fabricate 0,0")
                .isFalse();
        assertThat(update.hasLatestStopLon()).isFalse();
        assertThat(update.hasLatestStopName()).isFalse();
    }

    @Test
    void mapsTripMarkersForTheMap() {
        var reached = OffsetDateTime.parse("2026-10-26T10:05:00Z");
        var marker = GtfsQueryMapper.tripMarkersReply(List.of(new TripMarkerDto(
                        123, 52.52, 13.405, "10", "Trip 1", "route-id", "trip-id", 3, "Central Station", 120, reached)))
                .getItems(0);

        assertThat(marker.getTripUpdateId()).isEqualTo(123);
        assertThat(marker.getLat()).isEqualTo(52.52);
        assertThat(marker.getLon()).isEqualTo(13.405);
        assertThat(marker.getRouteShortName()).isEqualTo("10");
        assertThat(marker.getTripShortName()).isEqualTo("Trip 1");
        assertThat(marker.getRouteId()).isEqualTo("route-id");
        assertThat(marker.getTripId()).isEqualTo("trip-id");
        assertThat(marker.getRouteType()).isEqualTo(3);
        assertThat(marker.getStopName()).isEqualTo("Central Station");
        assertThat(marker.getDelaySeconds()).isEqualTo(120);
        assertThat(marker.hasReachedAt()).isTrue();
        assertThat(marker.getReachedAt().getSeconds()).isEqualTo(reached.toEpochSecond());
    }

    @Test
    void leavesOptionalTripMarkerFieldsAbsentWithoutAStaticMatch() {
        var marker = GtfsQueryMapper.tripMarkersReply(
                        List.of(new TripMarkerDto(0, 52.52, 13.405, null, null, null, null, null, null, null, null)))
                .getItems(0);

        assertThat(marker.hasRouteShortName()).isFalse();
        assertThat(marker.hasTripShortName()).isFalse();
        assertThat(marker.hasRouteId()).isFalse();
        assertThat(marker.hasTripId()).isFalse();
        assertThat(marker.hasRouteType()).isFalse();
        assertThat(marker.hasStopName()).isFalse();
        assertThat(marker.hasDelaySeconds()).isFalse();
        assertThat(marker.hasReachedAt()).isFalse();
    }

    @Test
    void leavesStaticDisplayNamesAbsentWhenNoStaticRowMatches() {
        var update = GtfsQueryMapper.tripUpdatesReply(page(tripUpdate(null, null, null)))
                .getItems(0);

        assertThat(update.hasTripShortName()).isFalse();
        assertThat(update.hasRouteShortName()).isFalse();
        assertThat(update.hasRouteLongName()).isFalse();
    }

    @Test
    void mapsStaticStopNameOnStopTimeUpdates() {
        var update = GtfsQueryMapper.stopTimeUpdatesReply(List.of(stopTimeUpdate("Central Station")))
                .getItems(0);

        assertThat(update.hasStopName()).isTrue();
        assertThat(update.getStopName()).isEqualTo("Central Station");
    }

    @Test
    void leavesStaticStopNameAbsentWhenNoStaticRowMatches() {
        var update = GtfsQueryMapper.stopTimeUpdatesReply(List.of(stopTimeUpdate(null)))
                .getItems(0);

        assertThat(update.hasStopName()).isFalse();
    }

    @Test
    void mapsAgencyNameOnTripUpdates() {
        var update = GtfsQueryMapper.tripUpdatesReply(page(tripUpdate("MTA", "Trip 1", "10", "Central - North")))
                .getItems(0);

        assertThat(update.hasAgencyName()).isTrue();
        assertThat(update.getAgencyName()).isEqualTo("MTA");
    }

    @Test
    void leavesAgencyNameAbsentWhenNoStaticAgencyMatches() {
        var update = GtfsQueryMapper.tripUpdatesReply(page(tripUpdate(null, null, null, null)))
                .getItems(0);

        assertThat(update.hasAgencyName()).isFalse();
    }

    @Test
    void mapsAgencyNamesOnStaticFeeds() {
        var feed = GtfsQueryMapper.staticFeedsReply(staticFeedPage(List.of("MTA", "NJ Transit")))
                .getItems(0);

        assertThat(feed.getAgencyNamesList()).isEqualTo(List.of("MTA", "NJ Transit"));
    }

    @Test
    void leavesAgencyNamesEmptyWhenNoAgencyRowWasLoaded() {
        var feed = GtfsQueryMapper.staticFeedsReply(staticFeedPage(List.of())).getItems(0);

        assertThat(feed.getAgencyNamesList().isEmpty()).isTrue();
    }

    @Test
    void mapsHttpValidatorsOnStaticFeeds() {
        var feed = GtfsQueryMapper.staticFeedsReply(staticFeedPage(List.of())).getItems(0);

        assertThat(feed.getObjectEtag()).isEqualTo("\"storage\"");
        assertThat(feed.getSourceEtag()).isEqualTo("\"source\"");
        assertThat(feed.getSourceLastModified()).isEqualTo("Mon, 12 Oct 2026 10:15:00 GMT");
    }

    @Test
    void mapsStaticAndRealtimeHealthSeparately() {
        var overview = new OverviewDto(
                3,
                0,
                0,
                0,
                0,
                0,
                null,
                new FeedHealthDto(2, 1, 0, 0),
                FeedHealthDto.of(Map.of("healthy", 4L, "error", 2L)));

        var reply = GtfsQueryMapper.toReply(overview);

        assertThat(reply.getStaticHealth().getHealthy()).isEqualTo(2);
        assertThat(reply.getStaticHealth().getWarning()).isEqualTo(1);
        assertThat(reply.getRealtimeHealth().getHealthy()).isEqualTo(4);
        assertThat(reply.getRealtimeHealth().getError()).isEqualTo(2);
        assertThat(reply.getRealtimeHealth().getWarning()).isEqualTo(0);
    }

    @Test
    void mapsLastTripUpdateOnlyWhenOneIsHeld() {
        var seen = OffsetDateTime.parse("2026-11-13T12:00:00Z");

        var held = GtfsQueryMapper.toReply(
                new OverviewDto(1, 2, 3, 4, 5, 6, seen, FeedHealthDto.of(Map.of()), FeedHealthDto.of(Map.of())));
        var none = GtfsQueryMapper.toReply(
                new OverviewDto(1, 2, 3, 4, 5, 6, null, FeedHealthDto.of(Map.of()), FeedHealthDto.of(Map.of())));

        assertThat(held.getLastTripUpdateAt().getSeconds()).isEqualTo(seen.toEpochSecond());
        assertThat(none.hasLastTripUpdateAt()).isFalse();
    }

    @Test
    void mapsKindAndPollStatusOnRealtimeFeeds() {
        var feed = new StaticFeedDto(
                "feed",
                "DE",
                "",
                "",
                "",
                "https://example.com/rt.pb",
                null,
                "\"etag\"",
                null,
                10,
                null,
                null,
                List.of(),
                "realtime",
                "NOT_MODIFIED",
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                List.of());
        var item = GtfsQueryMapper.staticFeedsReply(new PageResponse<>(List.of(feed), 0, 25, 1, 1))
                .getItems(0);

        assertThat(item.getKind()).isEqualTo("realtime");
        assertThat(item.getPollStatus()).isEqualTo(PollStatus.POLL_STATUS_NOT_MODIFIED);
        assertThat(item.getSourceEtag()).isEqualTo("\"etag\"");
        assertThat(item.getCountry()).isEqualTo("DE");
    }

    @Test
    void mapsValidationDetailOfTheLatestRun() {
        var feed = new StaticFeedDto(
                "feed",
                "DE",
                "sha256",
                "bucket",
                "object-key",
                null,
                null,
                null,
                null,
                1024,
                null,
                null,
                List.of(),
                "static",
                null,
                null,
                "persisting",
                null,
                OffsetDateTime.parse("2026-10-23T10:05:00Z"),
                "loaded",
                16L,
                16L,
                3L,
                List.of(new ValidationSampleDto(
                        "stops.txt",
                        108003,
                        "stop_lat",
                        "\"56030846.000000\" must be a number between -90 and 90",
                        "gtfs.latitude",
                        "ERROR")));
        var item = GtfsQueryMapper.staticFeedsReply(new PageResponse<>(List.of(feed), 0, 25, 1, 1))
                .getItems(0);

        assertThat(item.getValidationViolations()).isEqualTo(16);
        assertThat(item.getValidationSkippedRows()).isEqualTo(16);
        assertThat(item.getValidationWarnings()).isEqualTo(3);
        assertThat(item.getValidationSamplesCount()).isEqualTo(1);
        var sample = item.getValidationSamples(0);
        assertThat(sample.getFile()).isEqualTo("stops.txt");
        assertThat(sample.getLine()).isEqualTo(108003);
        assertThat(sample.getField()).isEqualTo("stop_lat");
        assertThat(sample.getType()).isEqualTo("gtfs.latitude");
        assertThat(sample.getSeverity()).isEqualTo("ERROR");
    }

    @Test
    void mapsAnInProgressIngestionRun() {
        var started = OffsetDateTime.parse("2026-12-20T10:00:00Z");
        var item = GtfsQueryMapper.staticFeedsReply(new PageResponse<>(
                        List.of(staticFeedWithIngestion("persisting", started, null, null)), 0, 25, 1, 1))
                .getItems(0);

        assertThat(item.getIngestionStage()).isEqualTo(IngestionStage.INGESTION_STAGE_PERSISTING);
        assertThat(item.getIngestionStartedAt().getSeconds()).isEqualTo(started.toEpochSecond());
        assertThat(item.hasIngestionFinishedAt())
                .as("a run without a finish time is still in progress")
                .isFalse();
        assertThat(item.hasIngestionOutcome()).isFalse();
    }

    @Test
    void mapsAFinishedIngestionRunWithItsOutcome() {
        var started = OffsetDateTime.parse("2026-12-20T10:00:00Z");
        var finished = OffsetDateTime.parse("2026-12-20T10:05:00Z");
        var item = GtfsQueryMapper.staticFeedsReply(new PageResponse<>(
                        List.of(staticFeedWithIngestion("validating", started, finished, "invalid")), 0, 25, 1, 1))
                .getItems(0);

        assertThat(item.getIngestionStage()).isEqualTo(IngestionStage.INGESTION_STAGE_VALIDATING);
        assertThat(item.getIngestionFinishedAt().getSeconds()).isEqualTo(finished.toEpochSecond());
        assertThat(item.getIngestionOutcome()).isEqualTo("invalid");
    }

    private static StaticFeedDto staticFeedWithIngestion(
            String stage, OffsetDateTime startedAt, OffsetDateTime finishedAt, String outcome) {
        return new StaticFeedDto(
                "feed",
                "DE",
                "sha256",
                "bucket",
                "object-key",
                null,
                null,
                null,
                null,
                1024,
                startedAt,
                null,
                List.of(),
                "static",
                null,
                null,
                stage,
                startedAt,
                finishedAt,
                outcome,
                null,
                null,
                null,
                List.of());
    }

    private static TripUpdateDto tripUpdateWithPosition(double lat, double lon, String stopName) {
        return new TripUpdateDto(
                1,
                "feed",
                OffsetDateTime.parse("2026-10-23T10:00:00Z"),
                OffsetDateTime.parse("2026-10-23T10:01:00Z"),
                "entity",
                "trip-id",
                "route-id",
                null,
                null,
                1,
                null,
                null,
                null,
                null,
                null,
                null,
                lat,
                lon,
                stopName,
                null,
                null);
    }

    private static PageResponse<TripUpdateDto> page(TripUpdateDto update) {
        return new PageResponse<>(List.of(update), 0, 25, 1, 1);
    }

    private static PageResponse<StaticFeedDto> staticFeedPage(List<String> agencyNames) {
        var feed = new StaticFeedDto(
                "feed",
                "DE",
                "sha256",
                "bucket",
                "object-key",
                "https://example.com/gtfs.zip",
                "\"storage\"",
                "\"source\"",
                "Mon, 12 Oct 2026 10:15:00 GMT",
                1024,
                OffsetDateTime.parse("2026-10-23T10:00:00Z"),
                OffsetDateTime.parse("2026-10-23T10:01:00Z"),
                agencyNames,
                "static",
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                List.of());
        return new PageResponse<>(List.of(feed), 0, 25, 1, 1);
    }

    private static TripUpdateDto tripUpdate(String tripShortName, String routeShortName, String routeLongName) {
        return tripUpdate(null, tripShortName, routeShortName, routeLongName);
    }

    private static TripUpdateDto tripUpdate(
            String agencyName, String tripShortName, String routeShortName, String routeLongName) {
        return tripUpdate(agencyName, tripShortName, routeShortName, routeLongName, null);
    }

    private static TripUpdateDto tripUpdate(
            String agencyName, String tripShortName, String routeShortName, String routeLongName, Integer routeType) {
        return new TripUpdateDto(
                1,
                "feed",
                OffsetDateTime.parse("2026-10-23T10:00:00Z"),
                OffsetDateTime.parse("2026-10-23T10:01:00Z"),
                "entity",
                "trip-id",
                "route-id",
                null,
                null,
                0,
                null,
                tripShortName,
                routeShortName,
                routeLongName,
                agencyName,
                routeType,
                null,
                null,
                null,
                null,
                null);
    }

    @Test
    void mapsWhetherAStopComesFromRealtimeData() {
        var live = GtfsQueryMapper.stopTimeUpdatesReply(List.of(stopTimeUpdate("Central Station", true)))
                .getItems(0);
        var scheduled = GtfsQueryMapper.stopTimeUpdatesReply(List.of(stopTimeUpdate("Central Station", false)))
                .getItems(0);

        assertThat(live.getRealtime()).isTrue();
        assertThat(scheduled.getRealtime())
                .as("rows filled in from the static schedule are not realtime")
                .isFalse();
    }

    private static StopTimeUpdateDto stopTimeUpdate(String stopName) {
        return stopTimeUpdate(stopName, true);
    }

    private static StopTimeUpdateDto stopTimeUpdate(String stopName, boolean realtime) {
        return new StopTimeUpdateDto(
                1, 1, "stop-id", null, null, null, null, null, null, null, null, stopName, null, null, null, realtime);
    }

    @Test
    void mapsStopCoordinatesForTheTripPath() {
        var update = GtfsQueryMapper.stopTimeUpdatesReply(List.of(new StopTimeUpdateDto(
                        1,
                        1,
                        "stop-id",
                        null,
                        null,
                        null,
                        null,
                        null,
                        null,
                        null,
                        null,
                        "Central Station",
                        52.52,
                        13.405,
                        null,
                        true)))
                .getItems(0);

        assertThat(update.hasStopLat()).isTrue();
        assertThat(update.hasStopLon()).isTrue();
        assertThat(update.getStopLat()).isEqualTo(52.52);
        assertThat(update.getStopLon()).isEqualTo(13.405);
    }

    @Test
    void mapsTheBoardDestinationOnlyWhenOneWasResolved() {
        var reply = GtfsQueryMapper.stationBoardReply(List.of(boardEntry("Central - North"), boardEntry(null)));

        var first = reply.getItems(0);
        assertThat(first.hasDestination()).isTrue();
        assertThat(first.getDestination()).isEqualTo("Central - North");
        assertThat(reply.getItems(1).hasDestination()).isFalse();
    }

    @Test
    void mapsTheBoardAgencyNameOnlyWhenOneWasResolved() {
        var reply = GtfsQueryMapper.stationBoardReply(List.of(boardEntry(null, "MTA"), boardEntry(null, null)));

        var first = reply.getItems(0);
        assertThat(first.hasAgencyName()).isTrue();
        assertThat(first.getAgencyName()).isEqualTo("MTA");
        assertThat(reply.getItems(1).hasAgencyName()).isFalse();
    }

    private static StationBoardEntryDto boardEntry(String destination) {
        return boardEntry(destination, null);
    }

    private static StationBoardEntryDto boardEntry(String destination, String agencyName) {
        return new StationBoardEntryDto(
                1L,
                "feed",
                "trip",
                "route",
                "10",
                "stop",
                "Stop",
                1,
                OffsetDateTime.now(),
                OffsetDateTime.now(),
                0,
                false,
                "SCHEDULED",
                destination,
                agencyName);
    }
}
