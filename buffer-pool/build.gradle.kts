@file:OptIn(ExperimentalWasmDsl::class)

import org.jetbrains.kotlin.gradle.ExperimentalWasmDsl
import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import org.jetbrains.kotlin.gradle.plugin.KotlinPlatformType
import org.jetbrains.kotlin.gradle.plugin.KotlinSourceSetTree
import org.jetbrains.kotlin.gradle.plugin.mpp.KotlinNativeTarget
import org.jetbrains.kotlin.konan.target.HostManager

plugins {
    alias(libs.plugins.kotlin.multiplatform)
    alias(libs.plugins.android.library)
    alias(libs.plugins.ktlint)
    alias(libs.plugins.maven.publish)
    alias(libs.plugins.dokka)
    signing
}

group = "com.ditchoom"
val isRunningOnGithub = System.getenv("GITHUB_REPOSITORY")?.isNotBlank() == true
val isArm64 = System.getProperty("os.arch") == "aarch64"

apply(from = "../gradle/setup.gradle.kts")

// Binary-compatibility gate: `checkKotlinAbi` (part of `check`) compares the public ABI with the dumps
// committed under api/<host>/; `updateKotlinAbi` rewrites them after an intentional change. A klib dump
// records its target set and that set is host-dependent (Apple targets build only on macOS, Linux
// targets only on Linux), so each host family keeps its own dump: api/macos/ and api/linux/. The
// jvm/android dumps appear in both and must agree. After an intentional change run `updateKotlinAbi`
// on a Mac, then mirror api/linux: jvm/android by copying, the klib by applying the macOS diff as a
// patch with the path rewritten (never by copying the file).
val abiHost =
    when {
        HostManager.hostIsMac -> "macos"
        HostManager.hostIsLinux -> "linux"
        else -> null
    }
if (abiHost != null) {
    kotlin {
        @OptIn(org.jetbrains.kotlin.gradle.dsl.abi.ExperimentalAbiValidation::class)
        abiValidation {
            referenceDumpDir.set(layout.projectDirectory.dir("api/$abiHost"))
        }
    }
}

@Suppress("UNCHECKED_CAST")
val getNextVersion = project.extra["getNextVersion"] as (Boolean) -> Any
// Honor -Pversion so local publishes can pin a version (e.g. -Pversion=4.3.0-SNAPSHOT)
// without being clobbered by Maven Central's getNextVersion auto-increment.
if (!project.hasProperty("version") || project.version == "unspecified") {
    project.version = getNextVersion(!isRunningOnGithub).toString()
}

repositories {
    google()
    mavenCentral()
}

kotlin {
    // Ensure consistent JDK version across all developer machines and CI
    jvmToolchain(21)

    // As in :buffer: a parameter check is another call under C1, on paths that are one real call.
    targets.matching { it.platformType == KotlinPlatformType.jvm || it.platformType == KotlinPlatformType.androidJvm }.all {
        compilations.all {
            compileTaskProvider.configure {
                compilerOptions {
                    freeCompilerArgs.addAll("-Xno-param-assertions", "-Xno-receiver-assertions", "-Xno-call-assertions")
                }
            }
        }
    }

    androidTarget {
        publishLibraryVariants("release")
        // Use JVM 1.8 for Android to maintain maximum compatibility
        compilerOptions.jvmTarget.set(JvmTarget.JVM_1_8)
        // Include commonTest in Android instrumented tests so the full
        // suite runs on a real emulator (ART), not just the host JVM.
        instrumentedTestVariant {
            sourceSetTree.set(KotlinSourceSetTree.test)
        }
    }
    jvm {
        // Java 17 is the oldest this jar runs on; its classes are built against that API, so nothing newer is called by accident.
        compilerOptions.jvmTarget.set(JvmTarget.JVM_17)
        compilations.named("main") {
            compileTaskProvider.configure { compilerOptions.freeCompilerArgs.add("-Xjdk-release=17") }
        }
    }
    js {
        outputModuleName.set("buffer-pool-kt")
        browser()
        nodejs()
    }
    wasmJs {
        browser()
        nodejs()
    }
    if (isRunningOnGithub) {
        // CI: register targets based on host OS (must match :buffer module)
        if (HostManager.hostIsMac) {
            macosArm64()
            iosArm64()
            iosSimulatorArm64()
            iosX64()
            watchosDeviceArm64()
            watchosSimulatorArm64()
            tvosArm64()
            tvosSimulatorArm64()
        }
        if (HostManager.hostIsLinux) {
            linuxX64()
            linuxArm64()
        }
    } else {
        if (HostManager.hostIsMac) {
            val osArch = System.getProperty("os.arch")
            if (osArch == "aarch64") {
                macosArm64()
            }
        } else if (HostManager.hostIsLinux) {
            linuxX64()
            // Register linuxArm64 on local Linux dev too (was previously CI-only). K/N
            // ships an aarch64 cross-compiler; required for downstream consumers
            // (socket, mqtt) that target linuxArm64 to resolve buffer's umbrella metadata.
            linuxArm64()
        }
    }
    // Link against simdutf (transitive dependency via :buffer module)
    if (HostManager.hostIsLinux || isRunningOnGithub) {
        targets.matching { it.name == "linuxX64" }.configureEach {
            val target = this as KotlinNativeTarget
            val simdutfLibDir =
                project(":buffer")
                    .layout.buildDirectory
                    .dir("simdutf/libs/linux-x64/lib")
                    .get()
                    .asFile
            target.binaries.all {
                linkerOpts(
                    "-L${simdutfLibDir.absolutePath}",
                    "-lsimdutf_wrapper",
                    "-lsimdutf",
                    "-lstdc++",
                )
            }
        }
        targets.matching { it.name == "linuxArm64" }.configureEach {
            val target = this as KotlinNativeTarget
            val simdutfLibDir =
                project(":buffer")
                    .layout.buildDirectory
                    .dir("simdutf/libs/linux-arm64/lib")
                    .get()
                    .asFile
            target.binaries.all {
                linkerOpts(
                    "-L${simdutfLibDir.absolutePath}",
                    "-lsimdutf_wrapper",
                    "-lsimdutf",
                    "-lstdc++",
                )
            }
        }
    }

    // -PnativeReleaseTests: also link the native tests as RELEASE binaries (linkReleaseTest<Target>), so that speed is measured
    // on what ships and not on debug code.
    if (project.hasProperty("nativeReleaseTests")) {
        targets.withType<KotlinNativeTarget>().configureEach {
            binaries.test(listOf(org.jetbrains.kotlin.gradle.plugin.mpp.NativeBuildType.RELEASE))
        }
        // runReleaseProbe<Target> runs BulkProbe on that release binary (the host's own targets): its PROBE lines are the figures.
        targets.withType<KotlinNativeTarget>().matching { it.name in setOf("macosArm64", "linuxX64", "linuxArm64") }.configureEach {
            val release = binaries.getTest(org.jetbrains.kotlin.gradle.plugin.mpp.NativeBuildType.RELEASE)
            tasks.register<Exec>("runReleaseProbe${name.replaceFirstChar { it.uppercase() }}") {
                dependsOn(release.linkTaskProvider)
                doFirst { commandLine(release.outputFile.absolutePath, "--ktest_filter=com.ditchoom.buffer.pool.BulkProbe.*") }
                commandLine("true")
            }
        }
    }

    applyDefaultHierarchyTemplate()

    sourceSets {
        commonMain.dependencies {
            api(project(":buffer"))
        }
        commonTest.dependencies {
            implementation(kotlin("test"))
            implementation(libs.kotlinx.coroutines.test)
        }
        jvmTest.dependencies {
            implementation(libs.lincheck)
        }
        // BulkProbe measures speed and asserts nothing, so no ordinary test run holds it.
        if (project.hasProperty("nativeReleaseTests")) nativeTest { kotlin.srcDir("src/nativeReleaseProbe/kotlin") }
        androidMain.dependencies {
            implementation(libs.androidx.startup.runtime)
        }

        // AGP 9 no longer auto-provides the default instrumentation runner;
        // declare androidx.test.runner (AndroidJUnitRunner) explicitly so it is
        // packaged into the androidTest APK.
        val androidInstrumentedTest by getting {
            dependencies {
                implementation(libs.androidx.test.runner)
                implementation(libs.androidx.test.rules)
                implementation(libs.androidx.test.core.ktx)
                implementation(libs.androidx.test.ext.junit)
            }
        }

        // Shared source set for JVM and Android
        val jvmCommonMain by creating {
            dependsOn(commonMain.get())
        }
        val jvmCommonTest by creating {
            dependsOn(commonTest.get())
        }
        jvmTest {
            dependsOn(jvmCommonTest)
        }
        androidUnitTest {
            dependsOn(jvmCommonTest)
        }
        jvmMain {
            dependsOn(jvmCommonMain)
        }
        androidMain {
            dependsOn(jvmCommonMain)
        }
    }
}

android {
    compileSdk = 36
    defaultConfig {
        minSdk = 28
    }
    namespace = "$group.buffer.pool"

    // Use Java 1.8 for Android to maintain maximum compatibility
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_1_8
        targetCompatibility = JavaVersion.VERSION_1_8
    }

    publishing {
        singleVariant("release") {
            withSourcesJar()
            withJavadocJar()
        }
    }
}

val javadocJar: TaskProvider<Jar> by tasks.registering(Jar::class) {
    archiveClassifier.set("javadoc")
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

    coordinates(publishedGroupId, "buffer-pool", project.version.toString())

    pom {
        name.set("Buffer Pool")
        description.set("Kotlin Multiplatform buffer pools for the buffer library: pooled buffers, chained writes, counting")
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

// The JVM suite twice, as in :buffer: jvmTest on :buffer's base classes, jvmFfmTest on what its multi-release
// jar gives a JDK 21+ consumer (FFM buffers).
tasks.register<Test>("jvmFfmTest") {
    description = "Runs JVM tests with FFM-backed BufferFactory (Java 21+)"
    group = "verification"
    dependsOn("compileTestKotlinJvm")
}

// Model checking in its own task, so jvmTest stays quick; no coverage agent may be attached to it (Lincheck
// then explores nothing and passes: see LincheckHarnessProbe).
tasks.register<Test>("lincheckTest") {
    description = "Model checks concurrent data structures with Lincheck"
    group = "verification"
    dependsOn("compileTestKotlinJvm")
    // Each class explores on one thread (13 minutes in a single JVM, the longest of them 4.5), so classes run in forks
    // side by side: the same classes with the same bounds, in a quarter of the wall time on 4 cores.
    maxParallelForks = Runtime.getRuntime().availableProcessors().coerceIn(1, 4)
    // A model check runs minutes with no output: name each test as it starts, so a long silence in a log says which one.
    testLogging { events("started", "failed") }
}

tasks.withType<Test>().configureEach {
    // No --add-opens for java.nio: the pool must work for a consumer who passes no JVM flag, and jvmTest (the base classes)
    // and the Android unit tests are where that shows.
    jvmArgs("-ea")
    if (name == "jvmTest" || name == "lincheckTest") jvmArgs("-Djdk.util.jar.enableMultiRelease=false")
    // Extra test-JVM flags, e.g. -PbufferTestJvmArgs=-XX:TieredStopAtLevel=1 (as in :buffer).
    providers.gradleProperty("bufferTestJvmArgs").orNull?.let { jvmArgs(it.split(' ')) }
}

afterEvaluate {
    val jvmTestTask = tasks.named<Test>("jvmTest").get()
    listOf("jvmFfmTest", "lincheckTest").forEach { name ->
        tasks.named<Test>(name) {
            testClassesDirs = jvmTestTask.testClassesDirs
            classpath = jvmTestTask.classpath
        }
    }
    tasks.named<Test>("lincheckTest") { filter { includeTestsMatching("*Lincheck*") } }
    listOf("jvmTest", "jvmFfmTest").forEach { name ->
        tasks.named<Test>(name) {
            filter {
                excludeTestsMatching("*Lincheck*")
                isFailOnNoMatchingTests = false
            }
        }
    }
}

ktlint {
    verbose.set(true)
    outputToConsole.set(true)
    android.set(true)
    filter {
        exclude("**/generated/**")
    }
}

dokka {
    dokkaSourceSets.configureEach {
        externalDocumentationLinks.register("kotlin-stdlib") {
            url("https://kotlinlang.org/api/latest/jvm/stdlib/")
            packageListUrl("https://kotlinlang.org/api/latest/jvm/stdlib/package-list")
        }
        reportUndocumented.set(false)
    }
}
