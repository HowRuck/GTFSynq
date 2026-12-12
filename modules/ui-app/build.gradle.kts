plugins {
    alias(libs.plugins.quarkus)
    alias(libs.plugins.vaadin)
    id("gtfsynq.quarkus-app-conventions")
}

// The Quarkus extension still owns the production frontend build; the Vaadin
// plugin exposes `vaadinPrepareFrontend` and `vaadinBuildFrontend` for running
// the frontend toolchain directly. Keep it on pnpm, matching .npmrc and
// pnpm-workspace.yaml. Neither task rewrites those files after a Vaadin bump;
// the Quarkus build does (see renovate.json5).
vaadin {
    pnpmEnable = true
}

dependencies {
    // Vaadin's BOM must win over Quarkus' where the two overlap.
    implementation(platform(libs.vaadin.bom))

    implementation(libs.vaadin.quarkus.extension)
    // The metrics view charts VictoriaMetrics query results with Chart.js.
    implementation(libs.vaadin.chartjs.wrapper)
    // Parses VictoriaMetrics' JSON replies and builds the Chart.js payload. Only
    // the JsonNode tree API is used, which needs no reflection in a native image.
    implementation(libs.jackson.databind)

    implementation(libs.quarkus.grpc)
    // Session-lock diagnostics run on a timer so a wedged lock is reported while it is still held.
    implementation(libs.quarkus.scheduler)

    // Nullness annotations for the packages annotated `@NullMarked` (the view models), so the
    // analyser proves a signal read is present instead of assuming the worst. Compile time only:
    // the annotations are not needed at runtime and are not packaged.
    compileOnly(libs.jspecify)

    // The layering rules in ArchitectureTest.read the compiled packages, so a dependency that
    // slips across a boundary fails the build instead of waiting for a review.
    testImplementation(libs.archunit)
}
