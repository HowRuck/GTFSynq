package org.example.gtfsynq.store.adapter.outbound.database;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.sql.SQLTimeoutException;
import java.time.Duration;
import java.util.concurrent.Executor;
import lombok.extern.slf4j.Slf4j;

/// Bounds one realtime write's JDBC statements in wall time.
///
/// A per-statement timeout bounds a single driver wait, not a write made of many
/// statements and batch executions: each one could consume the full timeout in turn
/// while the caller still holds the sink's flush lock. This budget puts one deadline
/// over every statement the write runs, setting both the driver query timeout (so a
/// running server query is cancelled) and the socket network timeout (so a read from
/// an unresponsive server or network fails) to the time remaining.
///
/// The network timeout is applied to the connection only while this write holds it and
/// the pool's previous value is restored on close. That keeps the bound scoped to the
/// realtime sink path, away from static feed COPYs and Flyway migrations.
@Slf4j
final class WriteTimeout implements AutoCloseable {

    private static final Executor DIRECT = Runnable::run;

    /// PostgreSQL SQL state for a statement cancelled at its query timeout (query_canceled).
    private static final String QUERY_CANCELED_SQL_STATE = "57014";

    /// A budget that applies no bounds, for repository methods outside the sink write path.
    static final WriteTimeout UNBOUNDED = new WriteTimeout();

    private final Connection connection;
    private final long deadlineNanos;
    private final int previousNetworkTimeoutMillis;
    private final boolean bounded;

    private WriteTimeout() {
        this.connection = null;
        this.deadlineNanos = 0;
        this.previousNetworkTimeoutMillis = 0;
        this.bounded = false;
    }

    private WriteTimeout(Connection connection, Duration timeout) throws SQLException {
        this.connection = connection;
        var timeoutMillis = timeout == null ? 0 : timeout.toMillis();
        this.bounded = timeoutMillis > 0;
        if (!bounded) {
            this.deadlineNanos = 0;
            this.previousNetworkTimeoutMillis = 0;
            return;
        }
        this.deadlineNanos = System.nanoTime() + timeout.toNanos();
        this.previousNetworkTimeoutMillis = connection.getNetworkTimeout();
        connection.setNetworkTimeout(DIRECT, clampToInt(remainingMillis()));
    }

    /// Starts a budget with the given wall-clock limit, or an unbounded one when the
    /// duration is null or not positive.
    static WriteTimeout start(Connection connection, Duration timeout) throws SQLException {
        if (timeout == null || timeout.isZero() || timeout.isNegative()) {
            return UNBOUNDED;
        }
        return new WriteTimeout(connection, timeout);
    }

    /// Applies the remaining budget to a statement right before it is executed.
    ///
    /// @param statement the statement about to execute
    /// @throws SQLException if the budget is already spent or the timeouts cannot be set
    void beforeExecute(PreparedStatement statement) throws SQLException {
        if (!bounded) {
            return;
        }
        var remaining = remainingMillis();
        if (remaining <= 0) {
            throw new SQLTimeoutException("Realtime database write exceeded its time budget", QUERY_CANCELED_SQL_STATE);
        }
        connection.setNetworkTimeout(DIRECT, clampToInt(remaining));
        statement.setQueryTimeout(clampToInt((remaining + 999) / 1000));
    }

    private long remainingMillis() {
        return (deadlineNanos - System.nanoTime()) / 1_000_000L;
    }

    private static int clampToInt(long millis) {
        return (int) Math.max(1, Math.min(Integer.MAX_VALUE, millis));
    }

    @Override
    public void close() {
        if (!bounded) {
            return;
        }
        try {
            if (!connection.isClosed()) {
                connection.setNetworkTimeout(DIRECT, previousNetworkTimeoutMillis);
            }
        } catch (SQLException e) {
            log.debug("Could not restore the connection network timeout after a realtime write", e);
        }
    }
}
