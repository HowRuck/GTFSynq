plugins {
    alias(libs.plugins.quarkus)
    id("gtfsynq.quarkus-app-conventions")
}

dependencies {
    implementation(libs.quarkus.rest)
    implementation(libs.quarkus.rest.jackson)
    implementation(libs.quarkus.grpc)
    implementation(libs.quarkus.jdbc.postgresql)
    // A/B test: ClickHouse query backend, selected per request (see docs/clickhouse-evaluation.md).
    implementation(libs.quarkus.jdbc.clickhouse)
}
