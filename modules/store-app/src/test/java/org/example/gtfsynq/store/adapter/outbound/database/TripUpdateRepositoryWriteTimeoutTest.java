package org.example.gtfsynq.store.adapter.outbound.database;

import static org.assertj.core.api.Assertions.*;

import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLTimeoutException;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import javax.sql.DataSource;
import org.example.gtfsynq.shared.model.dto.TripDescriptorDto;
import org.junit.jupiter.api.Test;

class TripUpdateRepositoryWriteTimeoutTest {

    private final AtomicInteger networkTimeout = new AtomicInteger(7_000);
    private final List<Integer> appliedNetworkTimeouts = new ArrayList<>();
    private final AtomicInteger queryTimeout = new AtomicInteger();
    private final AtomicInteger commits = new AtomicInteger();
    private final AtomicInteger rollbacks = new AtomicInteger();
    private volatile boolean autoCommit = true;
    private volatile boolean timeoutOnExecute;
    private volatile boolean runtimeOnExecute;

    @Test
    void theRealtimeWriteAppliesItsBudgetAndRestoresTheConnectionTimeout() {
        var repository = new TripUpdateRepository(dataSource(), Duration.ofSeconds(4));

        repository.write(rows());

        assertThat(queryTimeout.get())
                .as("statements in the sink write carry the configured budget")
                .isEqualTo(4);
        assertThat(appliedNetworkTimeouts.stream().anyMatch(value -> value > 0 && value <= 4_000))
                .as("the connection's socket timeout is bounded for the write")
                .isTrue();
        assertThat(networkTimeout.get())
                .as("the pooled connection keeps its original socket timeout")
                .isEqualTo(7_000);
        assertThat(commits.get()).as("an auto-commit write commits once").isEqualTo(1);
        assertThat(rollbacks.get()).isEqualTo(0);
        assertThat(autoCommit)
                .as("the pooled connection's auto-commit is restored")
                .isTrue();
    }

    @Test
    void aTimedOutWritePropagatesAndRestoresTheConnectionTimeout() {
        timeoutOnExecute = true;
        var repository = new TripUpdateRepository(dataSource(), Duration.ofSeconds(4));

        var failure = catchThrowableOfType(PersistenceException.class, () -> repository.write(rows()));
        assertThat(failure).isNotNull();

        assertThat(failure.getCause()).isInstanceOf(SQLTimeoutException.class);
        assertThat(networkTimeout.get()).isEqualTo(7_000);
        assertThat(commits.get()).isEqualTo(0);
        assertThat(rollbacks.get()).as("a failed auto-commit write rolls back").isEqualTo(1);
        assertThat(autoCommit).isTrue();
    }

    @Test
    void aRuntimeFailureRollsBackAnAutoCommitWrite() {
        runtimeOnExecute = true;
        var repository = new TripUpdateRepository(dataSource(), Duration.ofSeconds(4));

        var failure = catchThrowableOfType(IllegalStateException.class, () -> repository.write(rows()));

        assertThat(failure).isNotNull();
        assertThat(commits.get()).isEqualTo(0);
        assertThat(rollbacks.get()).isEqualTo(1);
        assertThat(autoCommit).isTrue();
    }

    @Test
    void anExistingTransactionRemainsCallerOwned() {
        autoCommit = false;
        var repository = new TripUpdateRepository(dataSource(), Duration.ofSeconds(4));

        repository.write(rows());

        assertThat(commits.get()).isEqualTo(0);
        assertThat(rollbacks.get()).isEqualTo(0);
        assertThat(autoCommit).isFalse();
    }

    private DataSource dataSource() {
        var connection = connection();
        return (DataSource) Proxy.newProxyInstance(
                getClass().getClassLoader(),
                new Class<?>[] {DataSource.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getConnection" -> connection;
                    case "toString" -> "timeout-test-datasource";
                    case "hashCode" -> System.identityHashCode(proxy);
                    case "equals" -> proxy == args[0];
                    default -> null;
                });
    }

    private Connection connection() {
        var statement = statement();
        return (Connection) Proxy.newProxyInstance(
                getClass().getClassLoader(),
                new Class<?>[] {Connection.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getNetworkTimeout" -> networkTimeout.get();
                    case "setNetworkTimeout" -> {
                        networkTimeout.set((Integer) args[1]);
                        appliedNetworkTimeouts.add((Integer) args[1]);
                        yield null;
                    }
                    case "isClosed" -> false;
                    case "getAutoCommit" -> autoCommit;
                    case "setAutoCommit" -> {
                        autoCommit = (Boolean) args[0];
                        yield null;
                    }
                    case "commit" -> {
                        commits.incrementAndGet();
                        yield null;
                    }
                    case "rollback" -> {
                        rollbacks.incrementAndGet();
                        yield null;
                    }
                    case "prepareStatement" -> statement;
                    case "toString" -> "timeout-test-connection";
                    case "hashCode" -> System.identityHashCode(proxy);
                    case "equals" -> proxy == args[0];
                    default -> null;
                });
    }

    private PreparedStatement statement() {
        return (PreparedStatement) Proxy.newProxyInstance(
                getClass().getClassLoader(),
                new Class<?>[] {PreparedStatement.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "setQueryTimeout" -> {
                        queryTimeout.set((Integer) args[0]);
                        yield null;
                    }
                    case "executeBatch" -> {
                        if (timeoutOnExecute) {
                            throw new SQLTimeoutException("Realtime database write exceeded its time budget", "57014");
                        }
                        if (runtimeOnExecute) {
                            throw new IllegalStateException("test runtime failure");
                        }
                        yield new int[] {1};
                    }
                    case "toString" -> "timeout-test-statement";
                    case "hashCode" -> System.identityHashCode(proxy);
                    case "equals" -> proxy == args[0];
                    default -> null;
                });
    }

    private static TripUpdateRows rows() {
        var descriptor = new TripDescriptorDto(
                42L,
                "entity",
                "feed",
                Instant.parse("2026-11-01T12:00:00Z"),
                "trip",
                "route",
                null,
                null,
                null,
                null,
                0L);
        return new TripUpdateRows(List.of(descriptor), List.of(), List.of(), List.of());
    }
}
