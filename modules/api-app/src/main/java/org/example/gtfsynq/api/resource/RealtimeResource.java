package org.example.gtfsynq.api.resource;

import jakarta.inject.Inject;
import jakarta.ws.rs.DefaultValue;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.PathParam;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.QueryParam;
import jakarta.ws.rs.core.MediaType;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import org.example.gtfsynq.api.dto.PageResponse;
import org.example.gtfsynq.api.dto.StationBoardEntryDto;
import org.example.gtfsynq.api.dto.StopTimeUpdateDto;
import org.example.gtfsynq.api.dto.TripUpdateDto;
import org.example.gtfsynq.api.repository.GtfsQueryRepository;

@Path("/api/rt")
@Produces(MediaType.APPLICATION_JSON)
public class RealtimeResource {

    private final GtfsQueryRepository repository;

    @Inject
    public RealtimeResource(GtfsQueryRepository repository) {
        this.repository = repository;
    }

    @GET
    @Path("/trip-updates")
    public PageResponse<TripUpdateDto> tripUpdates(
            @QueryParam("feedId") String feedId,
            @QueryParam("search") @DefaultValue("") String search,
            @QueryParam("agency") String agency,
            @QueryParam("route") String route,
            @QueryParam("routeType") Integer routeType,
            @QueryParam("page") @DefaultValue("0") int page,
            @QueryParam("size") @DefaultValue("25") int size,
            @QueryParam("sort") @DefaultValue("lastSeenAt") String sort,
            @QueryParam("dir") @DefaultValue("desc") String direction,
            @QueryParam("count") @DefaultValue("true") boolean count) {
        return repository.liveTripUpdates(feedId, search, agency, route, routeType, page, size, sort, direction, count);
    }

    @GET
    @Path("/trip-updates/{tripUpdateId}/stop-time-updates")
    public List<StopTimeUpdateDto> stopTimeUpdates(@PathParam("tripUpdateId") long tripUpdateId) {
        return repository.liveStopTimeUpdates(tripUpdateId);
    }

    /// The board of one merged stop cluster: live predictions with the static schedule filling
    /// the gaps of trips that are live. The window defaults to the next two hours from now;
    /// {@code from} and {@code to} are ISO-8601 instants.
    @GET
    @Path("/station-board")
    public List<StationBoardEntryDto> stationBoard(
            @QueryParam("stopUid") String stopUid,
            @QueryParam("direction") @DefaultValue("DEPARTURES") String direction,
            @QueryParam("from") String from,
            @QueryParam("to") String to,
            @QueryParam("limit") @DefaultValue("50") int limit) {
        var start = from == null ? Instant.now() : Instant.parse(from);
        var end = to == null ? start.plus(Duration.ofHours(2)) : Instant.parse(to);
        return repository.stationBoard(stopUid, direction, start, end, limit);
    }
}
