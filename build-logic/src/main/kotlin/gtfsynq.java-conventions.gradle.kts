import org.gradle.api.artifacts.VersionCatalogsExtension

plugins {
    java
    id("com.diffplug.spotless")
    // Adds the open-java-format step to Spotless; the formatter ships inside the
    // plugin, so no formatter dependency or version is declared here.
    id("dev.openjavaformat.java-format")
}

val catalog = extensions.getByType<VersionCatalogsExtension>().named("libs")

group = "org.example"
version = "0.0.1-SNAPSHOT"

dependencies {
    compileOnly(catalog.findLibrary("lombok").get())
    annotationProcessor(catalog.findLibrary("lombok").get())
    // JSpecify nullness annotations are compile-time only and are not packaged.
    compileOnly(catalog.findLibrary("jspecify").get())
    // AssertJ is the assertion library for every module's tests.
    testImplementation(catalog.findLibrary("assertj-core").get())
}

java {
    toolchain {
        languageVersion = JavaLanguageVersion.of(25)
        vendor = JvmVendorSpec.ADOPTIUM
    }
}

// javac prints a warning's location only for a lint category that is enabled; without these it
// reports "uses unchecked or unsafe operations" once per class with no file to go to, which makes
// `query_build(kind: "PROBLEMS")` a dead end. Enabled for every module, tests included.
tasks.withType<JavaCompile>().configureEach {
    options.release.set(25)
    options.compilerArgs.addAll(listOf("-Xlint:unchecked", "-Xlint:deprecation"))
}

spotless {
    java {
        targetExclude("build/generated/**")
        removeUnusedImports()
        importOrder()
    }
}

tasks.withType<Test>().configureEach {
    useJUnitPlatform()
}

// Quarkus derives a JPMS module name for every dependency that does not declare
// one, warning for each occurrence ("does not have a defined module name").
// Declare it in the manifest instead: the build stays quiet, and the name no
// longer changes if the group or artifact id is ever renamed.
tasks.withType<Jar>().configureEach {
    manifest {
        // `group` alone would resolve to the Jar task's task group, not the project's.
        attributes("Automatic-Module-Name" to "${project.group}.${project.name.replace('-', '.')}")
    }
}

// The generated protobuf code validates at runtime that protobuf-java is at
// least as new as the protoc that produced it, so the runtime must not be
// downgraded by a platform/BOM constraint.
configurations.configureEach {
    resolutionStrategy.eachDependency {
        if (requested.group == "com.google.protobuf") {
            useVersion(catalog.findVersion("protobuf").get().requiredVersion)
        }
    }
}
