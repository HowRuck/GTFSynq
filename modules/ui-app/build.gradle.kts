import gtfsynq.NodeFolderForkOption

plugins {
    alias(libs.plugins.quarkus)
    alias(libs.plugins.vaadin)
    id("gtfsynq.quarkus-app-conventions")
}

// The Quarkus extension still owns the production frontend build; the Vaadin
// plugin exposes `vaadinPrepareFrontend` and `vaadinBuildFrontend` for running
// the frontend toolchain directly. Both use Bun: `bunEnable` installs packages
// with Bun, and `nodeFolder` points Flow's Node lookups at the shim under
// toolchain/, which runs Vite on Bun. The path is resolved here because Flow
// reads it relative to the process working directory.
val nodeToolchain = layout.projectDirectory.dir("toolchain").asFile.absolutePath

vaadin {
    bunEnable = true
    nodeFolder = nodeToolchain
}

// Flow resolves `vaadin.build.node-folder` against the working directory of the
// process doing the frontend build, and the Quarkus build worker does not run in
// this module's directory. Hand the resolved path to the worker as a system
// property, which outranks application.yaml in Quarkus' config sources, instead
// of relying on the working directory.
//
// Dev mode is not covered by this: `vaadin.build.*` is read only by the build,
// and the dev bundle Flow builds on startup takes its tool settings from the
// generated `flow-build-info.json`, which the Quarkus build deletes from the
// output directory. Dev mode therefore still uses the Node that Vaadin manages
// under ~/.vaadin; production builds and CI use Bun.
quarkus {
    buildForkOptions(NodeFolderForkOption(nodeToolchain))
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
}
