import org.example.gtfsynq.buildlogic.JooqCodegenTask

plugins {
    alias(libs.plugins.quarkus)
    id("gtfsynq.quarkus-app-conventions")
    id("gtfsynq.jooq-codegen")
}

dependencies {
    implementation(libs.quarkus.rest)
    implementation(libs.quarkus.rest.jackson)
    implementation(libs.quarkus.grpc)
    implementation(libs.quarkus.jdbc.postgresql)
    // jOOQ runtime for the generated schema sources; the version is pinned in the
    // catalog because the Quarkus BOM does not manage jOOQ.
    implementation(libs.jooq)
}

// The schema owner is store-app, so codegen migrates an ephemeral database with its
// scripts rather than pointing at a running database.
tasks.named<JooqCodegenTask>("jooqCodegen") {
    packageName.set("org.example.gtfsynq.jooq")
    migrationsDirectory.set(layout.projectDirectory.dir("../store-app/src/main/resources/db/migration"))
}
