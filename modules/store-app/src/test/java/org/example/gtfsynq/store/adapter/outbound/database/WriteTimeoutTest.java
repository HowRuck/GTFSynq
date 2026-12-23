package org.example.gtfsynq.store.adapter.outbound.database;

import static org.assertj.core.api.Assertions.*;

import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLTimeoutException;
import java.time.Duration;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

class WriteTimeoutTest {

    private final AtomicInteger networkTimeout = new AtomicInteger(7_000);
    private final AtomicInteger queryTimeout = new AtomicInteger();

    private final Connection connection = connection();
    private final PreparedStatement statement = statement();

    @Test
    void appliesTheRemainingBudgetToTheStatementAndRestoresThePoolTimeout() throws Exception {
        try (var timeout = WriteTimeout.start(connection, Duration.ofSeconds(5))) {
            assertThat(networkTimeout.get() > 0 && networkTimeout.get() <= 5_000)
                    .as("the socket is bounded up front")
                    .isTrue();

            timeout.beforeExecute(statement);

            assertThat(queryTimeout.get())
                    .as("the server query gets the remaining budget in whole seconds")
                    .isEqualTo(5);
            assertThat(networkTimeout.get() > 0 && networkTimeout.get() <= 5_000)
                    .isTrue();
        }

        assertThat(networkTimeout.get())
                .as("the pool's network timeout is restored after the write")
                .isEqualTo(7_000);
    }

    @Test
    void failsBeforeExecutingOnceTheBudgetIsSpent() throws Exception {
        try (var timeout = WriteTimeout.start(connection, Duration.ofMillis(20))) {
            Thread.sleep(50);

            assertThatThrownBy(() -> timeout.beforeExecute(statement)).isInstanceOf(SQLTimeoutException.class);
        }

        assertThat(networkTimeout.get()).isEqualTo(7_000);
    }

    @Test
    void anUnboundedBudgetChangesNothing() throws Exception {
        try (var timeout = WriteTimeout.start(connection, Duration.ZERO)) {
            timeout.beforeExecute(statement);
        }

        assertThat(networkTimeout.get()).isEqualTo(7_000);
        assertThat(queryTimeout.get()).isEqualTo(0);
    }

    private Connection connection() {
        return (Connection) Proxy.newProxyInstance(
                getClass().getClassLoader(),
                new Class<?>[] {Connection.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getNetworkTimeout" -> networkTimeout.get();
                    case "setNetworkTimeout" -> {
                        networkTimeout.set((Integer) args[1]);
                        yield null;
                    }
                    case "isClosed" -> false;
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
                    case "toString" -> "timeout-test-statement";
                    case "hashCode" -> System.identityHashCode(proxy);
                    case "equals" -> proxy == args[0];
                    default -> null;
                });
    }
}
