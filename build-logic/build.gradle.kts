plugins {
    `kotlin-dsl`
}

kotlin {
    jvmToolchain(25)
}

dependencies {
    implementation(libs.spotless.plugin.gradle)
    // Provides the `dev.openjavaformat.java-format` plugin, which appends the
    // open-java-format step to Spotless and carries the formatter itself.
    implementation(libs.open.java.format.gradle.plugin)

    // Classpath of the jOOQ codegen task (gtfsynq.jooq-codegen): the task starts an
    // ephemeral TimescaleDB container, migrates it with Flyway and runs jOOQ codegen
    // against it, so these stay out of every application module.
    implementation(libs.jooq.codegen)
    implementation(libs.jooq.meta)
    implementation(libs.testcontainers.postgresql)
    implementation(libs.flyway.core)
    implementation(libs.flyway.database.postgresql.codegen)
    implementation(libs.postgresql.driver)
}
