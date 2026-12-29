plugins {
    alias(libs.plugins.quarkus)
    id("gtfsynq.quarkus-app-conventions")
}

dependencies {
    implementation(platform(libs.quarkus.amazon.services.bom))

    implementation(libs.quarkus.scheduler)
    implementation(libs.quarkus.messaging.kafka)
    implementation(libs.quarkus.jdbc.postgresql)
    implementation(libs.quarkus.flyway)
    // A/B test: dual-write into ClickHouse alongside PostgreSQL (see docs/clickhouse-evaluation.md).
    implementation(libs.quarkus.jdbc.clickhouse)

    // Reads the stored static feed archives back for validation. As in ingest-app, the extension
    // marks all HTTP clients optional, so the sync client needs one supplied explicitly.
    implementation(libs.quarkus.amazon.s3)
    implementation(libs.aws.sdk.url.connection.client)

    // Compile scope, not runtimeOnly: FlywayMigrationRunner calls
    // PostgreSQLConfigurationExtension.setTransactionalLock directly.
    implementation(libs.flyway.database.postgresql)
}
