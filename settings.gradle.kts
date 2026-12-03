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
        // alongside the platform it builds (25.4 is a pre-release).
        maven {
            name = "vaadinPrereleases"
            url = uri("https://maven.vaadin.com/vaadin-prereleases")
            content {
                includeGroupByRegex("com\\.vaadin.*")
            }
        }
        // Backstop for Avrea CI runners. Their ~/.gradle/init.d/avrea-mirror.gradle rewrites
        // every repository on repo.maven.apache.org, repo1.maven.org or the Google Central
        // mirror to cache.avrea.com, and Gradle then drops the duplicates, so a freshly
        // published artifact the mirror has not cached yet cannot fall through to Central.
        // The explicit :443 port keeps it on Maven Central
        // (a trailing dot fails Java TLS hostname checks) but no longer matches the runner's
        // rewrite regex, which expects "/" right after the host. Declared last so the mirror
        // stays the primary source.
        maven {
            name = "mavenCentralFallback"
            url = uri("https://repo.maven.apache.org:443/maven2")
        }
    }
}

plugins {
    id("org.gradle.toolchains.foojay-resolver-convention") version "1.0.0"
    id("com.gradle.develocity") version "4.6.1"
    id("com.autonomousapps.build-health") version "3.21.0"
    id("io.github.ag-libs.lathe") version "0.4.0"
    // Lathe's Gradle settings plugin is not yet resolvable from the Gradle Plugin Portal
    // (first-version review is pending). Uncomment once the plugin page resolves:
    // https://plugins.gradle.org/plugin/io.github.ag-libs.lathe
    // id("io.github.ag-libs.lathe") version "0.3.1"
}

dependencyResolutionManagement {
    repositories {
        mavenCentral()
        // Vaadin prereleases (the UI is built on a 25.4 pre-release).
        maven {
            name = "vaadinPrereleases"
            url = uri("https://maven.vaadin.com/vaadin-prereleases")
            content {
                includeGroupByRegex("com\\.vaadin.*")
            }
        }
        // Backstop for Avrea CI runners. Their ~/.gradle/init.d/avrea-mirror.gradle rewrites
        // every repository on repo.maven.apache.org, repo1.maven.org or the Google Central
        // mirror to cache.avrea.com, and Gradle then drops the duplicates, so a freshly
        // published artifact the mirror has not cached yet cannot fall through to Central.
        // The explicit :443 port keeps it on Maven Central
        // (a trailing dot fails Java TLS hostname checks) but no longer matches the runner's
        // rewrite regex, which expects "/" right after the host. Declared last so the mirror
        // stays the primary source.
        maven {
            name = "mavenCentralFallback"
            url = uri("https://repo.maven.apache.org:443/maven2")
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
