import org.example.gtfsynq.buildlogic.JooqCodegenTask

/// Registers the `jooqCodegen` task and wires its output into the main source set, so
/// generated sources are compiled (and regenerated whenever the migrations change) as part
/// of the ordinary build. Modules apply this plugin and configure the task's
/// `packageName` and `migrationsDirectory`; the defaults match the dev Compose stack.
val jooqCodegen = tasks.register<JooqCodegenTask>("jooqCodegen") {
    group = "jooq"
    description =
        "Generates jOOQ sources from the Flyway migrations in an ephemeral TimescaleDB container."
    dockerImage.convention("docker.io/timescale/timescaledb:2.32.3-pg18")
    outputDirectory.convention(layout.buildDirectory.dir("generated/sources/jooq"))
}

pluginManager.withPlugin("java") {
    extensions.getByType<SourceSetContainer>()["main"].java.srcDir(jooqCodegen.flatMap { it.outputDirectory })
    tasks.named("compileJava") { dependsOn(jooqCodegen) }
}
