package org.example.gtfsynq.api.backend;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.example.gtfsynq.api.dto.OverviewDto;
import org.example.gtfsynq.api.dto.PageResponse;
import org.example.gtfsynq.api.dto.RouteDto;
import org.example.gtfsynq.api.dto.StaticFeedDto;
import org.example.gtfsynq.api.dto.StationBoardEntryDto;
import org.example.gtfsynq.api.dto.StopClusterDto;
import org.example.gtfsynq.api.dto.StopDto;
import org.example.gtfsynq.api.dto.StopTimeUpdateDto;
import org.example.gtfsynq.api.dto.TripDto;
import org.example.gtfsynq.api.dto.TripMarkerDto;
import org.example.gtfsynq.api.dto.TripUpdateDto;

/// The read API every query backend implements.
///
/// {@link org.example.gtfsynq.api.repository.GtfsQueryRepository} is the PostgreSQL
/// implementation; {@link org.example.gtfsynq.api.repository.ClickHouseQueryRepository} is the
/// ClickHouse A/B implementation. {@link BackendRouter} picks one per request, so entry points
/// (REST resources, the gRPC service, the marker snapshot) depend only on this interface.
///
/// The signatures mirror the PostgreSQL repository exactly so both backends answer identically
/// shaped questions; each implementation is free to answer them with its own native SQL.
public interface QueryBackend {

    OverviewDto overview();

    List<String> feedIds();

    PageResponse<StaticFeedDto> staticFeeds(int page, int size);

    PageResponse<StaticFeedDto> staticFeeds(
            int page,
            int size,
            boolean includeRealtime,
            String feedId,
            String search,
            String kind,
            String sort,
            String direction);

    List<String> agencyNames(String feedId);

    PageResponse<RouteDto> routes(
            String feedId, String search, Integer routeType, int page, int size, String sort, String direction);

    PageResponse<StopDto> stops(
            String feedId, String search, Integer locationType, int page, int size, String sort, String direction);

    PageResponse<StopClusterDto> stopClusters(
            String feedId,
            String search,
            Integer minMemberCount,
            Integer maxMemberCount,
            Integer minFeedCount,
            boolean stationLevel,
            int page,
            int size,
            String sort,
            String direction);

    PageResponse<TripDto> trips(
            String feedId, String search, Integer directionId, int page, int size, String sort, String direction);

    PageResponse<TripUpdateDto> liveTripUpdates(
            String feedId,
            String search,
            String agency,
            String route,
            Integer routeType,
            int page,
            int size,
            String sort,
            String direction,
            boolean includeTotal);

    Optional<TripUpdateDto> liveTripUpdate(long tripUpdateId);

    List<TripMarkerDto> liveTripMarkers();

    List<StopTimeUpdateDto> liveStopTimeUpdates(long tripUpdateId);

    List<StationBoardEntryDto> stationBoard(String stopUid, String direction, Instant from, Instant to, int limit);
}
