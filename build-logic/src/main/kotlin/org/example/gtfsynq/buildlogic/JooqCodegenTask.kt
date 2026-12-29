package org.example.gtfsynq.buildlogic

import org.flywaydb.core.Flyway
import org.flywaydb.database.postgresql.PostgreSQLConfigurationExtension
import org.gradle.api.DefaultTask
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.provider.Property
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.InputDirectory
import org.gradle.api.tasks.OutputDirectory
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.TaskAction
import org.jooq.codegen.GenerationTool
import org.jooq.meta.jaxb.Configuration
import org.jooq.meta.jaxb.Database
import org.jooq.meta.jaxb.Generate
import org.jooq.meta.jaxb.Generator
import org.jooq.meta.jaxb.Jdbc
import org.jooq.meta.jaxb.Target
import org.testcontainers.postgresql.PostgreSQLContainer
import org.testcontainers.utility.DockerImageName

/// Generates jOOQ sources from the store-app Flyway migrations.
///
/// The task starts an ephemeral TimescaleDB container (the same image as the dev Compose
/// stack), migrates it with the same Flyway version the applications use, and runs jOOQ
/// codegen against the migrated schema. The schema therefore comes from the migrations
/// themselves - the single schema owner stays store-app - and the build needs no running
/// database, in dev or CI. The container is stopped when the action returns.
///
/// Configuration-cache safe: the action reads only declared task inputs and touches no
/// Project state.
abstract class JooqCodegenTask : DefaultTask() {

    /// The store-app migration directory; the schema is whatever these scripts build.
    @get:InputDirectory
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val migrationsDirectory: DirectoryProperty

    /// Java package of the generated sources.
    @get:Input
    abstract val packageName: Property<String>

    /// Container image providing PostgreSQL with the extensions the migrations need.
    @get:Input
    abstract val dockerImage: Property<String>

    @get:OutputDirectory
    abstract val outputDirectory: DirectoryProperty

    @TaskAction
    fun generate() {
        // jOOQ overwrites but never deletes, so a dropped table would leave its stale
        // generated class behind; start from an empty output directory.
        outputDirectory.get().asFile.deleteRecursively()
        val image = DockerImageName.parse(dockerImage.get()).asCompatibleSubstituteFor("postgres")
        val postgres = PostgreSQLContainer(image)
        try {
            postgres.start()
            val flyway = Flyway.configure()
                .dataSource(postgres.jdbcUrl, postgres.username, postgres.password)
                .locations("filesystem:${migrationsDirectory.get().asFile.absolutePath}")
            // Same remedy as store-app's FlywayTransactionalLockCustomizer: Flyway 13's
            // transaction-held schema lock self-deadlocks with the CREATE INDEX CONCURRENTLY
            // migrations (docs/development.md, "Long index builds"). The setting is only
            // reachable through the configuration extension - the property channels are
            // ignored - so it is set programmatically, exactly like the application does.
            val postgresql = flyway.getConfigurationExtension(PostgreSQLConfigurationExtension::class.java)
                ?: error("flyway-database-postgresql is not registered; cannot disable the transactional lock")
            postgresql.setTransactionalLock(false)
            flyway.load().migrate()

            val configuration = Configuration()
                .withJdbc(
                    Jdbc()
                        .withUrl(postgres.jdbcUrl)
                        .withUser(postgres.username)
                        .withPassword(postgres.password)
                )
                .withGenerator(
                    Generator()
                        .withDatabase(
                            Database()
                                .withName("org.jooq.meta.postgres.PostgresDatabase")
                                .withInputSchema("public")
                                // inputSchema only sets the default schema for generated
                                // references; the includes regex is what restricts generation,
                                // and it matches schema-qualified names - without the qualifier
                                // the TimescaleDB catalog tables are generated too.
                                .withIncludes("public\\..*")
                                // Flyway's own bookkeeping table is not application schema, and
                                // neither are the per-feed static partitions (<table>_p_<feed>,
                                // see V20261026_01__partition_static_tables): the loader addresses
                                // them through their parent tables only, and their set grows with
                                // every feed, so generating classes for them would churn the
                                // sources on each new feed.
                                .withExcludes("public\\.(flyway_schema_history|.*_p_.*)")
                                // TimescaleDB installs its functions (create_hypertable,
                                // drop_chunks, ...) into public, and jOOQ generates
                                // table-valued functions as tables by default. They are
                                // called through plain SQL, not through generated code.
                                .withTableValuedFunctions(false)
                                .withTableValuedFunctionsAsTables(false)
                                .withTableValuedFunctionsAsRoutines(false)
                        )
                        .withGenerate(
                            Generate()
                                .withPojos(true)
                                .withRecords(true)
                                .withInterfaces(false)
                                .withDaos(false)
                                .withRoutines(false)
                                .withImmutablePojos(false)
                        )
                        .withTarget(
                            Target()
                                .withPackageName(packageName.get())
                                .withDirectory(outputDirectory.get().asFile.absolutePath)
                        )
                )
            GenerationTool.generate(configuration)
        } finally {
            postgres.stop()
        }
    }
}
