plugins {
    `java-platform`
    alias(libs.plugins.maven.publish)
    signing
}

group = "com.ditchoom"
val isRunningOnGithub = System.getenv("GITHUB_REPOSITORY")?.isNotBlank() == true

apply(from = "../gradle/setup.gradle.kts")

@Suppress("UNCHECKED_CAST")
val getNextVersion = project.extra["getNextVersion"] as (Boolean) -> Any
// Honor -Pversion so local publishes can pin a version (e.g. -Pversion=4.3.0-SNAPSHOT)
// without being clobbered by Maven Central's getNextVersion auto-increment.
if (!project.hasProperty("version") || project.version == "unspecified") {
    project.version = getNextVersion(!isRunningOnGithub).toString()
}

val publishedGroupId: String by project
val libraryName: String by project
val siteUrl: String by project
val gitUrl: String by project
val licenseName: String by project
val licenseUrl: String by project
val developerOrg: String by project
val developerName: String by project
val developerEmail: String by project
val developerId: String by project

project.group = publishedGroupId

val signingInMemoryKey = project.findProperty("signingInMemoryKey")
val signingInMemoryKeyPassword = project.findProperty("signingInMemoryKeyPassword")
val isMainBranchGithub = System.getenv("GITHUB_REF") == "refs/heads/main"
val shouldSignAndPublish = isMainBranchGithub && signingInMemoryKey is String && signingInMemoryKeyPassword is String

if (shouldSignAndPublish) {
    signing {
        useInMemoryPgpKeys(
            signingInMemoryKey as String,
            signingInMemoryKeyPassword as String,
        )
        sign(publishing.publications)
    }
}

mavenPublishing {
    if (shouldSignAndPublish) {
        publishToMavenCentral()
        signAllPublications()
    }

    coordinates(publishedGroupId, "buffer-bom", project.version.toString())

    pom {
        name.set("Buffer BOM")
        description.set("One version for every module of the buffer library")
        url.set(siteUrl)

        licenses {
            license {
                name.set(licenseName)
                url.set(licenseUrl)
            }
        }
        developers {
            developer {
                id.set(developerId)
                name.set(developerName)
                email.set(developerEmail)
            }
        }
        organization {
            name.set(developerOrg)
        }
        scm {
            connection.set(gitUrl)
            developerConnection.set(gitUrl)
            url.set(siteUrl)
        }
    }
}

// Every module of a release. buffer-flow is not one: it retired at 7.0.
val multiplatformModules =
    listOf(
        "buffer",
        "buffer-pool",
        "buffer-text",
        "buffer-secure",
        "buffer-codec",
        "buffer-compression",
        "buffer-crypto",
        "buffer-codec-kotlinx-serialization",
        "buffer-kotlinx-io",
        "buffer-ktor",
        "buffer-okio",
        "buffer-sqldelight",
    )
val jvmModules = listOf("buffer-codec-processor", "buffer-codec-schema", "buffer-codec-gradle-plugin")

dependencies {
    constraints {
        (multiplatformModules + jvmModules).forEach { api("$publishedGroupId:$it:${project.version}") }
        // Gradle reaches a target's artifact through the module above; Maven names it directly.
        multiplatformModules.forEach { module ->
            listOf("jvm", "android").forEach { api("$publishedGroupId:$module-$it:${project.version}") }
        }
    }
}

// A module that publishes and is not listed above would be left out of the BOM unnoticed.
tasks.register("verifyBom") {
    group = "verification"
    description = "Fails if a published module is missing from the BOM, or the BOM lists one that is not published."
    val published =
        rootProject.subprojects
            .filter { it.name != "buffer-bom" && it.name != "buffer-flow" }
            .filter { "libs.plugins.maven.publish" in it.buildFile.readText() }
            .map { it.name }
            .toSet()
    val listed = (multiplatformModules + jvmModules).toSet()
    doLast {
        check(published == listed) { "published but not in the BOM: ${published - listed}; in the BOM but not published: ${listed - published}" }
    }
}

tasks.named("check") { dependsOn("verifyBom") }
