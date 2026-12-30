package org.example.gtfsynq.api.repository;

import java.sql.SQLException;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import org.example.gtfsynq.api.dto.ValidationSampleDto;
import org.example.gtfsynq.jooq.enums.FeedIdEnum;
import org.jooq.Record;
import org.jooq.SortOrder;
import org.jooq.conf.Settings;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.ObjectMapper;

/// Shared statics of the query repositories in this package: search normalization, sort
/// resolution, feed enum lookup, and the result-set/record readers. Package-private; the
/// repositories in this package are the only callers.
final class QuerySupport {

    static final int MAX_PAGE_SIZE = 200;

    /// Upper bound that keeps OFFSET pagination bounded (and avoids int overflow).
    static final int MAX_PAGE = 100_000;

    private static final int MIN_SEARCH_LENGTH = 3;

    private static final int MAX_SEARCH_LENGTH = 100;

    private static final ObjectMapper JSON = new ObjectMapper();

    private QuerySupport() {}
    /// Parses the retained validation samples of the latest run from the jsonb column the feed
    /// query aggregates; realtime rows and runs without validation read as an empty list.
    static List<ValidationSampleDto> validationSamples(String json) {
        if (json == null || json.isBlank()) {
            return List.of();
        }
        try {
            var samples = new ArrayList<ValidationSampleDto>();
            for (var node : JSON.readTree(json)) {
                samples.add(new ValidationSampleDto(
                        node.get("file").stringValue(),
                        node.get("line").asLong(),
                        node.get("field").stringValue(),
                        node.get("message").stringValue(),
                        node.path("type").stringValue(),
                        node.path("severity").stringValue()));
            }
            return samples;
        } catch (JacksonException e) {
            throw new IllegalStateException("could not parse validation samples", e);
        }
    }

    /// The text of a jsonb column as the driver returns it (a PGobject), or null.
    static String jsonText(Record r, String column) {
        var value = r.get(column, Object.class);
        if (value instanceof org.postgresql.util.PGobject pg) {
            return pg.getValue();
        }
        return value == null ? null : value.toString();
    }

    static String normalizedSearch(String search) {
        if (search == null) {
            return null;
        }
        var term = search.strip();
        if (term.length() < MIN_SEARCH_LENGTH) {
            return null;
        }
        return term.length() > MAX_SEARCH_LENGTH ? term.substring(0, MAX_SEARCH_LENGTH) : term;
    }

    static void addLike(List<Object> parameters, String term) {
        parameters.add(likePattern(term));
    }

    /// The escaped %term% pattern of the ILIKE predicates; backslash is their ESCAPE character.
    static String likePattern(String term) {
        var escaped = term.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_");
        return "%" + escaped + "%";
    }

    static String sortColumn(Map<String, String> allowed, String requested, String fallback) {
        return requested == null ? fallback : allowed.getOrDefault(requested, fallback);
    }

    static String direction(String requested) {
        return "desc".equalsIgnoreCase(requested) ? "DESC" : "ASC";
    }

    /// The jOOQ sort order for a request direction.
    static SortOrder sortOrder(String requested) {
        return "desc".equalsIgnoreCase(requested) ? SortOrder.DESC : SortOrder.ASC;
    }

    /// The generated feed enum for a request feed id. Unknown literals keep the old
    /// CAST(? AS feed_id_enum) failure mode - a server error, not an empty page - because
    /// lookupLiteral returns null and .eq(null) would silently render IS NULL.
    static FeedIdEnum feedEnum(String feedId) {
        var feed = FeedIdEnum.lookupLiteral(feedId);
        if (feed == null) {
            throw new IllegalStateException(
                    "Failed to query GTFS data", new IllegalArgumentException("unknown feed id: " + feedId));
        }
        return feed;
    }

    static boolean hasText(String value) {
        return value != null && !value.isBlank();
    }

    /// A primitive int column read the way {@link java.sql.ResultSet#getInt} behaved before the
    /// move onto the DSL context: SQL NULL reads as 0 rather than null.
    static int getInt(Record r, String column) {
        Integer value = r.get(column, Integer.class);
        return value == null ? 0 : value;
    }

    /// An aggregated text array as a list; absent stays empty rather than null.
    /// The string array of a text[] column; null reads as an empty list. jOOQ may already have
    /// converted the driver's array, so every representation is accepted.
    static List<String> stringList(Record r, String column) {
        var value = r.get(column, Object.class);
        if (value instanceof String[] strings) {
            return List.of(strings);
        }
        if (value instanceof Object[] objects) {
            return Arrays.stream(objects).map(String::valueOf).toList();
        }
        if (value instanceof java.sql.Array array) {
            try {
                return List.of((String[]) array.getArray());
            } catch (SQLException e) {
                throw new IllegalStateException("could not read array column " + column, e);
            }
        }
        return List.of();
    }

    /// A timestamptz column normalized to UTC, matching what the JDBC driver's
    /// getObject(OffsetDateTime.class) returned before the DSL conversion.
    static OffsetDateTime utc(Record r, String column) {
        var value = r.get(column, OffsetDateTime.class);
        return value == null ? null : value.withOffsetSameInstant(ZoneOffset.UTC);
    }

    /// jOOQ settings shared by the read repositories: the driver-level query timeout
    /// backstop behind the datasource's server-side statement_timeout (application.yaml,
    /// gtfsynq.api.query-timeout), and record-component mapping so DTO records map from
    /// query rows by name (snake_case columns match camelCase components). The server
    /// error stays primary; the timeout catches a hung driver or dead socket the server
    /// cannot cancel.
    static Settings settings(Duration queryTimeout) {
        return new Settings()
                .withQueryTimeout(Math.toIntExact(queryTimeout.toSeconds()))
                .withMapRecordComponentParameterNames(true);
    }
}
