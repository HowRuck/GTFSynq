package org.example.gtfsynq.store.service;

import io.quarkus.runtime.StartupEvent;
import jakarta.annotation.Priority;
import jakarta.enterprise.event.Observes;
import jakarta.inject.Inject;
import jakarta.inject.Singleton;
import java.util.Arrays;
import javax.sql.DataSource;
import org.eclipse.microprofile.config.inject.ConfigProperty;
import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.MigrationInfo;
import org.flywaydb.core.api.MigrationState;
import org.flywaydb.core.api.configuration.FluentConfiguration;
import org.flywaydb.database.postgresql.PostgreSQLConfigurationExtension;

/// Applies the Flyway migrations at startup, ahead of the Kafka consumers.
///
/// Why this class exists instead of the Quarkus flyway extension's {@code migrate-at-start}:
/// Flyway 13 holds its schema-lock connection's transaction open for the whole migrate run. A
/// CREATE INDEX CONCURRENTLY script - executed on a second connection because its sibling .conf
/// sets {@code executeInTransaction=false} - then waits for that very transaction once it has
/// written history rows: a self-deadlock that hung provisioning of a fresh database at
/// V20261214_03, the first concurrent migration deep in the chain, and would hang any future
/// concurrent migration applied together with earlier pending ones. Flyway's own remedy is
/// {@code postgresql.transactional.lock=false} (a session-level advisory lock instead of a
/// transaction-held one), but the Quarkus extension exposes no property for it and the embedded
/// API ignores the env-var and system-property channels, so it is set here programmatically.
///
/// The extension stays enabled ({@code migrate-at-start: false} only) so its build-time
/// native-image registrations keep applying; this runner replaces just the startup migrate call
/// and reads the same {@code quarkus.flyway.*} keys. The observer priority puts the migration
/// ahead of {@code SmallRyeReactiveMessagingLifecycle}, which starts the Kafka consumers on the
/// same StartupEvent without a priority of its own, preserving the guarantee that the schema
/// exists before any writer runs. A migration failure propagates and fails the boot, as the
/// extension's call did.
///
/// The runner also refuses to boot when zero migrations resolve from {@code locations}: with
/// migrate-at-start false the extension's resource registration is pruned from the build chain,
/// so a native image built without {@code quarkus.native.resources.includes} silently shipped no
/// migration scripts - Flyway merely warned and started anyway, which on a fresh database would
/// mean an empty schema. Failing loudly turns that class of packaging mistake into a boot
/// failure instead.
@Singleton
public class FlywayMigrationRunner {

    private final DataSource dataSource;

    private final String locations;

    private final boolean validateOnMigrate;

    private final boolean baselineOnMigrate;

    @Inject
    FlywayMigrationRunner(
            DataSource dataSource,
            @ConfigProperty(name = "quarkus.flyway.locations") String locations,
            @ConfigProperty(name = "quarkus.flyway.validate-on-migrate") boolean validateOnMigrate,
            @ConfigProperty(name = "quarkus.flyway.baseline-on-migrate") boolean baselineOnMigrate) {
        this.dataSource = dataSource;
        this.locations = locations;
        this.validateOnMigrate = validateOnMigrate;
        this.baselineOnMigrate = baselineOnMigrate;
    }

    @Priority(100)
    void migrateOnStart(@Observes StartupEvent event) {
        FluentConfiguration config = Flyway.configure()
                .dataSource(dataSource)
                .locations(locations)
                .validateOnMigrate(validateOnMigrate)
                .baselineOnMigrate(baselineOnMigrate);
        PostgreSQLConfigurationExtension postgresql =
                config.getConfigurationExtension(PostgreSQLConfigurationExtension.class);
        if (postgresql == null) {
            throw new IllegalStateException(
                    "flyway-database-postgresql is not registered; cannot disable the transactional lock");
        }
        postgresql.setTransactionalLock(false);
        Flyway flyway = new Flyway(config);
        MigrationInfo[] all = flyway.info().all();
        boolean anyResolved = Arrays.stream(all)
                .anyMatch(m -> m.getState() != MigrationState.MISSING_SUCCESS
                        && m.getState() != MigrationState.MISSING_FAILED);
        if (all.length == 0 || !anyResolved) {
            throw new IllegalStateException("no migrations resolved from " + locations
                    + "; the migration scripts are missing from the runtime classpath"
                    + " (native image: check quarkus.native.resources.includes)");
        }
        flyway.migrate();
    }
}
