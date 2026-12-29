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
import java.util.List;
import java.util.Map;
import javax.sql.DataSource;
import org.eclipse.microprofile.config.inject.ConfigProperty;
import org.postgresql.util.PGobject;

/// Metadata-driven copier from PostgreSQL to ClickHouse, used by every mirror that can read
/// its rows back from PostgreSQL instead of re-deriving them (static revisions, bookkeeping,
/// merge tables).
///
/// Reading back from PostgreSQL guarantees the ClickHouse copy carries exactly the values the
/// PostgreSQL write produced - including the upsert CASE logic of {@code feed_poll_state} - so
/// the mirror never re-implements write semantics and cannot drift from them. The column list
/// comes from the {@link ResultSet} metadata, so a Postgres migration that adds a column only
/// needs the matching ClickHouse DDL column, not a code change here.
///
/// Type mapping follows the schema notes in clickhouse/schema.sql: {@link Time} becomes the
/// string {@code HH:mm:ss}, Postgres enums ({@link PGobject}) become their label string,
/// booleans become 1/0 for {@code UInt8}, everything else passes through.
@ApplicationScoped
public class ClickHouseCopy {

    private static final int BATCH_SIZE = 5000;

    /// Fixed-width so the ClickHouse Time parser always sees HH:mm:ss (LocalTime.toString
    /// drops the seconds when they are zero).
    private static final java.time.format.DateTimeFormatter TIME_FORMAT =
            java.time.format.DateTimeFormatter.ofPattern("HH:mm:ss");

    private final DataSource postgres;
    private final DataSource clickHouse;
    private final boolean enabled;

    @Inject
    public ClickHouseCopy(
            DataSource postgres,
            @io.quarkus.agroal.DataSource("clickhouse") DataSource clickHouse,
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
        var columns = new ArrayList<String>();
        var jdbcTypes = new ArrayList<Integer>();
        for (var i = 1; i <= meta.getColumnCount(); i++) {
            columns.add(meta.getColumnLabel(i).toLowerCase());
            jdbcTypes.add(meta.getColumnType(i));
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
                    bind(insert, i + 1, rs, i + 1, jdbcTypes.get(i));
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
