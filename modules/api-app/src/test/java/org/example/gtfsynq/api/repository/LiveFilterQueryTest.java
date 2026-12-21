package org.example.gtfsynq.api.repository;

import static org.assertj.core.api.Assertions.assertThat;

import org.example.gtfsynq.api.repository.GtfsQueryRepository.BoundSql;
import org.junit.jupiter.api.Test;

class LiveFilterQueryTest {

    @Test
    void routeFilterSplitsIntoStaticTripAndPublishedBranches() {
        var branches = GtfsQueryRepository.liveFilterBranches(null, null, null, "152", null);

        assertThat(branches).hasSize(2);
        assertThat(branches.get(0).from()).contains("FROM static_trips t");
        assertThat(branches.get(0).where()).contains("t.route_id ILIKE ?");
        assertThat(branches.get(1).from()).contains("FROM rt_trip_updates_meta m");
        assertThat(branches.get(1).where())
                .contains("m.route_id ILIKE ?")
                .contains("NOT EXISTS (SELECT 1 FROM static_trips");
        assertThat(branches.get(0).parameters()).containsExactly("%152%");
        assertThat(branches.get(1).parameters()).containsExactly("%152%");
    }

    @Test
    void routeTypeFilterStartsBothBranchesFromStaticRoutes() {
        var branches = GtfsQueryRepository.liveFilterBranches(null, null, null, null, 2);

        assertThat(branches).hasSize(2);
        assertThat(branches).allSatisfy(branch -> {
            assertThat(branch.from()).contains("FROM static_routes r");
            assertThat(branch.where()).contains("r.route_type = ?");
            assertThat(branch.parameters()).containsExactly(2);
        });
    }

    @Test
    void agencyFilterKeepsTheEmptyAgencyBranchesOnlyWithoutRouteType() {
        assertThat(GtfsQueryRepository.liveFilterBranches(null, null, "PolRegio", null, null))
                .hasSize(4)
                .filteredOn(branch -> branch.where().contains("a.agency_id = ''"))
                .hasSize(2);

        assertThat(GtfsQueryRepository.liveFilterBranches(null, null, "PolRegio", "152", null))
                .hasSize(4);

        assertThat(GtfsQueryRepository.liveFilterBranches(null, null, "PolRegio", null, 2))
                .hasSize(2)
                .noneSatisfy(branch -> assertThat(branch.where()).contains("a.agency_id = ''"));

        assertThat(GtfsQueryRepository.liveFilterBranches(null, null, "PolRegio", "152", 2))
                .hasSize(2);
    }

    @Test
    void agencyBranchesJoinRoutesThroughTheNullSafeAgencyId() {
        var branches = GtfsQueryRepository.liveFilterBranches(null, null, "PolRegio", null, null);

        var withRouteRow = branches.get(0);
        assertThat(withRouteRow.from())
                .contains("r.agency_id = a.agency_id OR (r.agency_id IS NULL AND a.agency_id = '')");
        assertThat(withRouteRow.where()).contains("a.agency_name = ?");
        assertThat(withRouteRow.parameters()).containsExactly("PolRegio");
    }

    @Test
    void feedAndSearchConditionsArePushedIntoEveryBranch() {
        var branches = GtfsQueryRepository.liveFilterBranches("gtfs-de", "ice", null, "152", null);

        assertThat(branches).hasSize(2).allSatisfy(branch -> {
            assertThat(branch.where())
                    .contains("h.feed_id = CAST(? AS feed_id_enum)")
                    .contains("coalesce(m.entity_id, '')");
            // Branch predicate first, then feed, then search, in textual ? order.
            assertThat(branch.parameters()).containsExactly("%152%", "gtfs-de", "%ice%");
        });
    }

    @Test
    void routeAndRouteTypeCombineInTwoBranches() {
        var branches = GtfsQueryRepository.liveFilterBranches(null, null, null, "152", 2);

        assertThat(branches).hasSize(2);
        assertThat(branches.get(0).where()).contains("t.route_id ILIKE ?", "r.route_type = ?");
        assertThat(branches.get(1).where()).contains("m.route_id ILIKE ?", "r.route_type = ?");
        assertThat(branches.get(0).parameters()).containsExactly("%152%", 2);
        assertThat(branches.get(1).parameters()).containsExactly("%152%", 2);
    }

    @Test
    void disjunctiveBranchConditionsAreParenthesized() {
        // An unparenthesized OR would bind looser than the surrounding ANDs and let the branch
        // match rows outside its agency and feed conditions.
        var branches = GtfsQueryRepository.liveFilterBranches("gtfs-de", null, "PolRegio", null, null);

        assertThat(branches)
                .filteredOn(branch -> branch.where().contains("m.route_id IS NULL"))
                .singleElement()
                .satisfies(branch -> assertThat(branch.where()).contains("(m.route_id IS NULL OR NOT EXISTS"));
    }

    @Test
    void countQueryUnionsTheBranchesWithoutLimits() {
        var branches = GtfsQueryRepository.liveFilterBranches(null, null, null, "152", null);
        BoundSql query = GtfsQueryRepository.liveCountQuery(branches);

        assertThat(query.sql())
                .startsWith("SELECT count(*) FROM (")
                .contains(" UNION ALL ")
                .endsWith(") u")
                .doesNotContain("LIMIT");
        assertThat(query.parameters()).containsExactly("%152%", "%152%");
    }

    @Test
    void drivePageQueryLimitsEachBranchToTheRowsThatCanReachThePage() {
        var branches = GtfsQueryRepository.liveFilterBranches(null, null, null, "152", null);
        BoundSql query = GtfsQueryRepository.liveDrivePageQuery(branches, "lastSeenAt", "desc", 2, 50);

        // Two branches, each limited to (page + 1) * size = 150 rows, then the outer cut.
        assertThat(countOccurrences(query.sql(), " LIMIT ?)")).isEqualTo(2);
        assertThat(query.sql())
                .contains(" ORDER BY h.last_seen_at DESC, h.trip_update_id DESC LIMIT ?)")
                .endsWith(" ORDER BY last_seen_at DESC, trip_update_id DESC LIMIT ? OFFSET ?");
        assertThat(query.parameters()).containsExactly("%152%", 150L, "%152%", 150L, 50L, 100L);
    }

    @Test
    void drivePageQueryMapsSortKeysToQualifiedInnerAndAliasOuterColumns() {
        var branches = GtfsQueryRepository.liveFilterBranches(null, null, null, "152", null);
        BoundSql query = GtfsQueryRepository.liveDrivePageQuery(branches, "tripId", "asc", 0, 50);

        assertThat(query.sql())
                .contains(" ORDER BY m.trip_id ASC, h.trip_update_id DESC LIMIT ?)")
                .endsWith(" ORDER BY trip_id ASC, trip_update_id DESC LIMIT ? OFFSET ?");
    }

    @Test
    void walkPageQueryEvaluatesEachFilterAsParenthesizedSemiJoinPredicates() {
        BoundSql query = GtfsQueryRepository.liveWalkPageQuery(
                "gtfs-de", "ice", "PolRegio", "152", 2, "lastSeenAt", "desc", 1, 50);

        assertThat(query.sql())
                .startsWith("SELECT h.trip_update_id FROM rt_trip_updates_hot h")
                .contains("JOIN rt_trip_updates_meta m ON m.id = h.trip_update_id")
                .contains("h.feed_id = CAST(? AS feed_id_enum)")
                .contains("(EXISTS (SELECT 1 FROM static_trips t")
                .contains("OR (NOT EXISTS (SELECT 1 FROM static_trips t")
                .contains("a.agency_name = ?")
                .contains("r.route_type = ?")
                .contains("t.route_id ILIKE ?")
                .contains("m.route_id ILIKE ?")
                .endsWith(" ORDER BY h.last_seen_at DESC, h.trip_update_id DESC LIMIT ? OFFSET ?");
        // feed, search, route x2, routeType x2, agency x3, then limit and offset.
        assertThat(query.parameters())
                .containsExactly(
                        "gtfs-de", "%ice%", "%152%", "%152%", 2, 2, "PolRegio", "PolRegio", "PolRegio", 50L, 50L);
    }

    @Test
    void walkPageQueryOmitsAbsentFilters() {
        BoundSql query = GtfsQueryRepository.liveWalkPageQuery(null, null, null, "152", null, null, null, 0, 50);

        assertThat(query.sql())
                .doesNotContain("agency_name")
                .doesNotContain("route_type")
                .doesNotContain("feed_id = CAST")
                .contains("t.route_id ILIKE ?")
                .contains("m.route_id ILIKE ?");
        assertThat(query.parameters()).containsExactly("%152%", "%152%", 50L, 0L);
    }

    @Test
    void driveFormThresholdScalesWithTheSquareRootOfTheHotTable() {
        assertThat(GtfsQueryRepository.driveFormThreshold(100)).isEqualTo(1000);
        assertThat(GtfsQueryRepository.driveFormThreshold(10_000)).isEqualTo(1000);
        assertThat(GtfsQueryRepository.driveFormThreshold(1_000_000)).isEqualTo(10_000);
        assertThat(GtfsQueryRepository.driveFormThreshold(100_000_000)).isEqualTo(100_000);
    }

    @Test
    void likePatternEscapesTheLikeWildcardsAndTheEscapeCharacter() {
        assertThat(GtfsQueryRepository.likePattern("a%b_c\\d")).isEqualTo("%a\\%b\\_c\\\\d%");
        assertThat(GtfsQueryRepository.likePattern("plain")).isEqualTo("%plain%");
    }

    private static int countOccurrences(String text, String token) {
        var count = 0;
        for (var index = text.indexOf(token); index >= 0; index = text.indexOf(token, index + 1)) {
            count++;
        }
        return count;
    }
}
