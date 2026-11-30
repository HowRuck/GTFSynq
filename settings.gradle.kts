// Gradle still marks the central repository declaration as @Incubating (since 6.8) without a
// stable replacement; suppress the unstable-API inspection rather than spreading the repositories
// across every project.
@file:Suppress("UnstableApiUsage", "GradleUnstableApiUsage")

pluginManagement {
    includeBuild("build-logic")
    repositories {
        gradlePluginPortal()
        mavenCentral()
        // The Vaadin Gradle plugin is published to the prerelease repository
        // alongside the platform it builds (25.4 is an alpha).
        maven {
            name = "vaadinPrereleases"
            url = uri("https://maven.vaadin.com/vaadin-prereleases")
            content {
                includeGroupByRegex("com\\.vaadin.*")
            }
        }
        // Backstop for CI runners whose Maven mirror replaces mavenCentral() and has not
        // cached a freshly bumped artifact yet: fall through to real Central. Declared last
        // so the mirror stays the primary source, and under the repo1.maven.org host (the runner appears to rewrite repo.maven.apache.org too) so a
        // mirror rewrite of mavenCentral() does not rewrite this one too.
        maven {
            name = "mavenCentralFallback"
            url = uri("https://repo1.maven.org/maven2")
        }
    }
}

plugins {
    id("org.gradle.toolchains.foojay-resolver-convention") version "1.0.0"
    id("com.gradle.develocity") version "4.6.1"
    id("com.autonomousapps.build-health") version "3.21.0"
    id("io.github.ag-libs.lathe") version "0.3.1"
    // Lathe's Gradle settings plugin is not yet resolvable from the Gradle Plugin Portal
    // (first-version review is pending). Uncomment once the plugin page resolves:
    // https://plugins.gradle.org/plugin/io.github.ag-libs.lathe
    // id("io.github.ag-libs.lathe") version "0.3.1"
}

dependencyResolutionManagement {
    repositories {
        mavenCentral()
        // Vaadin prereleases (the UI is built on a 25.4 alpha).
        maven {
            name = "vaadinPrereleases"
            url = uri("https://maven.vaadin.com/vaadin-prereleases")
            content {
                includeGroupByRegex("com\\.vaadin.*")
            }
        }
        // Backstop for CI runners whose Maven mirror replaces mavenCentral() and has not
        // cached a freshly bumped artifact yet: fall through to real Central. Declared last
        // so the mirror stays the primary source, and under the repo1.maven.org host (the runner appears to rewrite repo.maven.apache.org too) so a
        // mirror rewrite of mavenCentral() does not rewrite this one too.
        maven {
            name = "mavenCentralFallback"
            url = uri("https://repo1.maven.org/maven2")
        }
    }
}

// Publish a build scan to the free public service (https://scans.gradle.com) for
// every build, so developer machines and CI runs alike produce a shareable
// report. Agreeing to the terms here keeps publishing non-interactive.
// Opt a single local build out with `--no-scan`.
develocity {
    buildScan {
        termsOfUseUrl = "https://gradle.com/help/legal-terms-of-use"
        termsOfUseAgree = "yes"
        publishing.onlyIf { true }
    }
}

enableFeaturePreview("NO_IMPLICIT_LOOKUP_IN_PARENT_PROJECTS")

rootProject.name = "GTFSynq"

include("shared", "ingest-app", "store-app", "api-app", "ui-app")

project(":shared").projectDir = file("modules/shared")
project(":ingest-app").projectDir = file("modules/ingest-app")
project(":store-app").projectDir = file("modules/store-app")
project(":api-app").projectDir = file("modules/api-app")
project(":ui-app").projectDir = file("modules/ui-app")
