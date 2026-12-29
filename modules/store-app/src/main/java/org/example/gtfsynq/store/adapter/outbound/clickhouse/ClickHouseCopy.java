package org.example.gtfsynq.store.adapter.outbound.clickhouse;

import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Time;
import java.sql.Timestamp;
import java.sql.Types;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import javax.sql.DataSource;
import lombok.extern.slf4j.Slf4j;
import org.eclipse.microprofile.config.inject.ConfigProperty;
import org.postgresql.util.PGobject;

/// Metadata-driven copier from PostgreSQL to ClickHouse, used by every mirror that can read
/// its rows back from PostgreSQL instead of re-deriving them (static revisions, bookkeeping,
/// merge tables).
///
/// Reading back from PostgreSQL guarantees the ClickHouse copy carries exactly the values the
/// PostgreSQL write produced - including the upsert CASE logic of {@code feed_poll_state} - so
/// the mirror never re-implements write semantics and cannot drift from them. The column list
/// comes from the {@link ResultSet} metadata; columns the ClickHouse target table does not
/// have are skipped (logged once per table), so a Postgres migration that adds a column never
/// breaks the mirror - adding the matching ClickHouse DDL column stays optional.
///
/// Type mapping follows the schema notes in clickhouse/schema.sql: {@link Time} becomes the
/// string {@code HH:mm:ss}, Postgres enums ({@link PGobject}) become their label string,
/// booleans become 1/0 for {@code UInt8}, everything else passes through.
@ApplicationScoped
@Slf4j
public class ClickHouseCopy {

    private static final int BATCH_SIZE = 5000;

    /// Fixed-width so the ClickHouse Time parser always sees HH:mm:ss (LocalTime.toString
    /// drops the seconds when they are zero).
    private static final java.time.format.DateTimeFormatter TIME_FORMAT =
            java.time.format.DateTimeFormatter.ofPattern("HH:mm:ss");

    private final DataSource postgres;
    private final DataSource clickHouse;
    private final boolean enabled;

    /// Columns of each ClickHouse target table, so the INSERT only names columns it has.
    private final Map<String, Set<String>> chColumnCache = new ConcurrentHashMap<>();

    /// Tables whose skipped-column note was already logged.
    private final Set<String> skipLogged = ConcurrentHashMap.newKeySet();

    @Inject
    public ClickHouseCopy(
            DataSource postgres,
            @io.quarkus.agroal.DataSource("click-house") DataSource clickHouse,
            @ConfigProperty(name = "gtfsynq.clickhouse.enabled", defaultValue = "false") boolean enabled) {
        this.postgres = postgres;
        this.clickHouse = clickHouse;
        this.enabled = enabled;
    }

    public boolean enabled() {
        return enabled;
    }

    /// Copies every row of {@code pgTable} into {@code chTable}.
    ///
    /// @return the number of rows copied
    public int copyAll(String pgTable, String chTable) throws SQLException {
        return copyWhere(pgTable, chTable, "", List.of(), Map.of());
    }

    /// Copies the rows of {@code pgTable} matching {@code whereSql} into {@code chTable}.
    ///
    /// @param whereSql SQL fragment after {@code WHERE}, may be empty; table and column names
    ///     are constants of the callers, never user input
    /// @param params bind values for {@code whereSql}, in order
    /// @param extraColumns columns appended to every inserted row that the Postgres table does
    ///     not have (for example the ClickHouse {@code loaded_at} version column)
    /// @return the number of rows copied
    public int copyWhere(
            String pgTable, String chTable, String whereSql, List<Object> params, Map<String, Object> extraColumns)
            throws SQLException {
        var select = "SELECT * FROM " + pgTable + (whereSql.isEmpty() ? "" : " WHERE " + whereSql);
        try (var readConnection = postgres.getConnection()) {
            // Stream the result set: with autoCommit on, the Postgres driver buffers the whole
            // result in heap regardless of fetchSize - a 45M-row stop_times copy OOMs the app.
            readConnection.setAutoCommit(false);
            try (var read = readConnection.prepareStatement(select)) {
                read.setFetchSize(BATCH_SIZE);
                for (var i = 0; i < params.size(); i++) {
                    read.setObject(i + 1, params.get(i));
                }
                try (var rs = read.executeQuery()) {
                    return insert(rs, chTable, extraColumns);
                }
            } finally {
                readConnection.rollback();
            }
        }
    }

    /// Streams one result set into {@code chTable} in batches.
    private int insert(ResultSet rs, String chTable, Map<String, Object> extraColumns) throws SQLException {
        var meta = rs.getMetaData();
        var target = clickHouseColumns(chTable);
        // INSERT column, the ResultSet column it reads from, and that column's JDBC type.
        // Postgres columns the ClickHouse table lacks are dropped; the ResultSet index stays
        // the original one, so it is carried explicitly instead of implied by position.
        var columns = new ArrayList<String>();
        var rsIndices = new ArrayList<Integer>();
        var jdbcTypes = new ArrayList<Integer>();
        var skipped = new ArrayList<String>();
        for (var i = 1; i <= meta.getColumnCount(); i++) {
            var column = meta.getColumnLabel(i).toLowerCase();
            if (target.contains(column)) {
                columns.add(column);
                rsIndices.add(i);
                jdbcTypes.add(meta.getColumnType(i));
            } else {
                skipped.add(column);
            }
        }
        if (!skipped.isEmpty() && skipLogged.add(chTable)) {
            log.info("ClickHouse table {} has no column(s) {}; the copy skips them", chTable, skipped);
        }
        var allColumns = new ArrayList<>(columns);
        allColumns.addAll(extraColumns.keySet());
        var insertSql = "INSERT INTO "
                + chTable
                + " ("
                + String.join(", ", allColumns)
                + ") VALUES ("
                + String.join(", ", java.util.Collections.nCopies(allColumns.size(), "?"))
                + ")";

        var total = 0;
        try (var writeConnection = clickHouse.getConnection();
                var insert = writeConnection.prepareStatement(insertSql)) {
            var pending = 0;
            while (rs.next()) {
                for (var i = 0; i < columns.size(); i++) {
                    bind(insert, i + 1, rs, rsIndices.get(i), jdbcTypes.get(i));
                }
                var extraIndex = columns.size();
                for (var value : extraColumns.values()) {
                    bindExtra(insert, ++extraIndex, value);
                }
                insert.addBatch();
                if (++pending >= BATCH_SIZE) {
                    insert.executeBatch();
                    pending = 0;
                }
                total++;
            }
            if (pending > 0) {
                insert.executeBatch();
            }
        }
        return total;
    }

    /// Columns the ClickHouse target table actually has, cached per table. The Postgres side
    /// can carry columns the ClickHouse schema deliberately omits (the static_feeds
    /// route/stop/trip counters, which ClickHouse derives at read time); naming them in the
    /// INSERT would fail with NO_SUCH_COLUMN. Table and database names are caller constants,
    /// never user input, like the rest of the generated SQL.
    private Set<String> clickHouseColumns(String chTable) throws SQLException {
        var cached = chColumnCache.get(chTable);
        if (cached != null) {
            return cached;
        }
        var dot = chTable.indexOf('.');
        var database = dot < 0 ? "currentDatabase()" : "'" + chTable.substring(0, dot) + "'";
        var table = dot < 0 ? chTable : chTable.substring(dot + 1);
        var names = new HashSet<String>();
        try (var connection = clickHouse.getConnection();
                var statement = connection.createStatement();
                var rs = statement.executeQuery("SELECT name FROM system.columns WHERE database = " + database
                        + " AND table = '" + table + "'")) {
            while (rs.next()) {
                names.add(rs.getString(1));
            }
        }
        chColumnCache.put(chTable, names);
        return names;
    }

    /// Binds an extra column value with the same type-aware setters as regular columns.
    ///
    /// A raw {@code setObject(Timestamp)} takes a different driver code path than
    /// {@code setTimestamp} and renders the value in the JVM default zone instead of the
    /// connection's - which shifted every extra {@code loaded_at}/{@code updated_at} column by
    /// the local offset while regular columns were correct.
    private static void bindExtra(PreparedStatement insert, int target, Object value) throws SQLException {
        switch (value) {
            case null -> insert.setNull(target, Types.VARCHAR);
            case Timestamp timestamp -> insert.setTimestamp(target, timestamp);
            case Time time -> insert.setString(target, TIME_FORMAT.format(time.toLocalTime()));
            case java.sql.Date date -> insert.setDate(target, date);
            case Boolean bool -> insert.setInt(target, bool ? 1 : 0);
            default -> insert.setObject(target, value);
        }
    }

    private static void bind(PreparedStatement insert, int target, ResultSet rs, int source, int jdbcType)
            throws SQLException {
        var value = rs.getObject(source);
        if (value == null) {
            insert.setNull(target, jdbcType == Types.OTHER ? Types.VARCHAR : jdbcType);
            return;
        }
        switch (value) {
            case Timestamp timestamp -> insert.setTimestamp(target, timestamp);
            case Time time -> insert.setString(target, TIME_FORMAT.format(time.toLocalTime()));
            case java.sql.Date date -> insert.setDate(target, date);
            case PGobject pgObject -> insert.setString(target, pgObject.getValue());
            case Boolean bool -> insert.setInt(target, bool ? 1 : 0);
            default -> insert.setObject(target, value);
        }
    }
}
