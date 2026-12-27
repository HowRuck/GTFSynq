package org.example.gtfsynq.store.config;

import io.quarkus.flyway.FlywayConfigurationCustomizer;
import jakarta.inject.Singleton;
import org.flywaydb.core.api.configuration.FluentConfiguration;
import org.flywaydb.database.postgresql.PostgreSQLConfigurationExtension;

/// Switches Flyway's PostgreSQL schema lock from transaction-level to session-level.
///
/// Flyway 13 defaults to a transaction-held advisory lock ({@code postgresql.transactional.lock=true}),
/// kept on the lock connection for the whole migrate run. A CREATE INDEX CONCURRENTLY script - run on a
/// second connection because its sibling .conf sets {@code executeInTransaction=false} - then waits for
/// that very transaction once it has written history rows: a self-deadlock that hung provisioning of a
/// fresh database at V20261214_03, the first concurrent migration deep in the chain, and would hang any
/// future concurrent migration applied together with earlier pending ones. Session-level locks
/// ({@code postgresql.transactional.lock=false}) are Flyway's own remedy; no PgBouncer sits in front of
/// this datasource, so giving up the transaction-pooling compatibility costs nothing.
///
/// The extension exposes no property for the setting and its embedded API ignores the env-var and
/// system-property channels, so it is set here through the configuration-customizer SPI. The extension
/// keeps running the migration itself (migrate-at-start stays true): its startup ordering ahead of the
/// Kafka consumers and its build-time native-image resource registration are unchanged.
@Singleton
public class FlywayTransactionalLockCustomizer implements FlywayConfigurationCustomizer {

    @Override
    public void customize(FluentConfiguration configuration) {
        PostgreSQLConfigurationExtension postgresql =
                configuration.getConfigurationExtension(PostgreSQLConfigurationExtension.class);
        if (postgresql == null) {
            throw new IllegalStateException(
                    "flyway-database-postgresql is not registered; cannot disable the transactional lock");
        }
        postgresql.setTransactionalLock(false);
    }
}
