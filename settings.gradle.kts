pluginManagement {
    repositories {
        // The com.ditchoom.boringssl.provision plugin now ships to the Gradle Plugin Portal + Maven
        // Central (stable), so it resolves through gradlePluginPortal()/mavenCentral() below at the
        // pinned version (see provisionVersion). This scoped mavenLocal is retained only for local dev
        // against an unreleased -SNAPSHOT publish (e.g. :boringssl-provision:publishToMavenLocal on
        // alien1): its content filter admits ONLY the com.ditchoom.boringssl.* groups, so an unrelated
        // ~/.m2 artifact can never shadow a real Portal/Central dependency (a bare mavenLocal() would).
        // It is a no-op for the stable default resolve; drop it entirely if -SNAPSHOT dev is not needed.
        mavenLocal {
            content { includeGroupByRegex("com\\.ditchoom\\.boringssl.*") }
        }
        google()
        gradlePluginPortal()
        mavenCentral()
    }
    // Pin the provision plugin version from a property so the same build drives a local -SNAPSHOT dev
    // publish + the published stable release. Default is the current stable (resolved from the Portal).
    val provisionVersion = providers.gradleProperty("boringsslPluginVersion").orNull ?: "0.0.6"
    resolutionStrategy {
        eachPlugin {
            if (requested.id.id == "com.ditchoom.boringssl.provision") useVersion(provisionVersion)
        }
    }
}

rootProject.name = "buffer"

plugins {
    id("org.gradle.toolchains.foojay-resolver-convention") version "1.0.0"
    id("com.gradle.develocity") version ("4.4.2")
}
develocity {
    buildScan {
        uploadInBackground.set(System.getenv("CI") != null)
        publishing.onlyIf { System.getenv("CI") != null }
        termsOfUseUrl.set("https://gradle.com/help/legal-terms-of-use")
        termsOfUseAgree.set("yes")
    }
}

// Monorepo modules
include(":buffer")
include(":buffer-compression")
include(":buffer-text")
include(":buffer-pool")
include(":buffer-testkit")
include(":buffer-codec")
include(":buffer-codec-schema")
include(":buffer-codec-processor")
include(":buffer-codec-gradle-plugin")
include(":buffer-codec-test")
include(":buffer-codec-parity")
include(":buffer-1brc")
include(":buffer-codec-bench")
include(":buffer-crypto")
include(":buffer-codec-kotlinx-serialization")
include(":buffer-kotlinx-io")
include(":buffer-ktor")
include(":buffer-okio")
include(":buffer-sqldelight")
include(":buffer-bom")
include(":buffer-minified-app")

// Gradle's `latest.release` picks the highest version whose status is "release", and Maven Central has no notion of a
// prerelease, so the status in the published Gradle Module Metadata is what keeps an alpha from being anyone's
// default. Gradle writes "release" for every non-SNAPSHOT Maven publication and ignores `project.status`
// (gradle/gradle#12600), so a prerelease's metadata is rewritten to "milestone" right after it is generated, before
// signing. A release (plain x.y.z) is untouched.
gradle.afterProject {
    if (Regex("""-(alpha|beta|rc)""", RegexOption.IGNORE_CASE).containsMatchIn(version.toString())) {
        tasks.withType(org.gradle.api.publish.tasks.GenerateModuleMetadata::class.java).configureEach {
            doLast {
                val metadata = outputFile.get().asFile
                val rewritten = metadata.readText().replace("\"org.gradle.status\": \"release\"", "\"org.gradle.status\": \"milestone\"")
                check(rewritten != metadata.readText()) { "no release status to rewrite in $metadata" }
                metadata.writeText(rewritten)
            }
        }
    }
}
