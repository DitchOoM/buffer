@file:OptIn(ExperimentalWasmDsl::class)

import org.jetbrains.kotlin.gradle.ExperimentalWasmDsl
import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import org.jetbrains.kotlin.gradle.plugin.KotlinPlatformType
import org.jetbrains.kotlin.gradle.plugin.KotlinSourceSetTree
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
        outputModuleName.set("buffer-codec-kt")
        browser()
        // Mocha's default 2 s per test is a timing budget, not a check: WireSizeTest's composition laws walk
        // 3000 random sizes (0.32 s on this Mac's node, past 2 s on a loaded CI runner, where Kotlin/JS
        // emulates the Long under WireSize). Same 10 s as :buffer; the browser runner's comes from karma.config.d.
        nodejs { testTask { useMocha { timeout = "10s" } } }
    }
    wasmJs {
        browser()
        nodejs { testTask { useMocha { timeout = "10s" } } }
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

    applyDefaultHierarchyTemplate()
    sourceSets {
        // Shared source set for JVM and Android — both consume the same
        // OwnedBytesHandle actual since `PlatformBuffer` is itself the
        // platform boundary, and the handle is a thin internal wrapper.
        val jvmCommonMain by creating {
            dependsOn(commonMain.get())
        }
        jvmMain {
            dependsOn(jvmCommonMain)
        }
        androidMain {
            dependsOn(jvmCommonMain)
        }
        commonMain.dependencies {
            api(project(":buffer"))
            api(project(":buffer-pool"))
            api(libs.kotlinx.coroutines.core)
        }
        commonTest.dependencies {
            implementation(project(":buffer-testkit"))
            implementation(kotlin("test"))
            implementation(libs.kotlinx.coroutines.test)
        }
        jvmTest.dependencies {
            implementation(libs.lincheck)
        }

        // AGP 9 no longer auto-provides the default instrumentation runner;
        // declare androidx.test.runner (AndroidJUnitRunner) explicitly so it is
        // packaged into the androidTest APK (otherwise connectedDebugAndroidTest
        // crashes with ClassNotFoundException: androidx.test.runner.AndroidJUnitRunner).
        val androidInstrumentedTest by getting {
            dependencies {
                implementation(libs.androidx.test.runner)
                implementation(libs.androidx.test.rules)
                implementation(libs.androidx.test.core.ktx)
                implementation(libs.androidx.test.ext.junit)
            }
        }
    }
}

android {
    compileSdk = 36
    defaultConfig {
        minSdk = 28
    }
    namespace = "$group.buffer.codec"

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

    coordinates(publishedGroupId, "buffer-codec", project.version.toString())

    pom {
        name.set("Buffer Codec")
        description.set("Kotlin Multiplatform protocol codec system for the buffer library")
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

// Apple metadata reconciliation is handled by the two-host release merge in
// .github/workflows/validate-artifacts.yaml (same as buffer, buffer-compression,
// and buffer-crypto): each host publishes its own umbrella metadata
// module, and CI unions the .module variants and the umbrella JAR's PSM
// (kotlin-project-structure-metadata.json). Publishing the umbrella on both hosts
// (rather than disabling it on macOS and hand-injecting Apple variants into the
// Linux .module) is what lets the merged PSM carry the Apple source sets that
// downstream `compileAppleMainKotlinMetadata` needs.

// jvmTest runs on what :buffer's multi-release jar gives a JDK 21+ consumer (FFM buffers); this runs the stream
// and codec suites on its base classes too.
tasks.register<Test>("jvmJava8Test") {
    description = "Runs the stream tests with the base BufferFactory"
    group = "verification"
    dependsOn("compileTestKotlinJvm")
    jvmArgs("-Djdk.util.jar.enableMultiRelease=false")
    filter {
        includeTestsMatching("com.ditchoom.buffer.*Stream*")
        // The encode path takes pooled io runs; here it runs as on a JDK 17 consumer who opens no module.
        includeTestsMatching("com.ditchoom.buffer.codec.*")
        // lincheckTest runs the model checks on this very classpath and with this very -Djdk.util.jar.enableMultiRelease=false;
        // a second run here is the same exploration again (two minutes of it) and proves nothing the first did not.
        excludeTestsMatching("*Lincheck*")
    }
}

// Model checking in its own task, so jvmTest stays quick; no coverage agent may be attached to it (Lincheck
// then explores nothing and passes: see LincheckHarnessProbe).
tasks.register<Test>("lincheckTest") {
    description = "Model checks the single-owner release of an Encoded message with Lincheck"
    group = "verification"
    dependsOn("compileTestKotlinJvm")
    jvmArgs("-Djdk.util.jar.enableMultiRelease=false")
    // A model check runs minutes with no output: name each test as it starts, so a long silence in a log says which one.
    testLogging { events("started", "failed") }
}

// The chunk allocation gates again with escape analysis off: the gates warm and take the fewest bytes, which a JIT that
// scalar-replaces a lease wrapper in some forks and not in others passes in the forks where it does. With escape analysis
// off a zero holds by construction, in every fork.
tasks.register<Test>("jvmTestNoEscapeAnalysis") {
    description = "StreamProcessorChunkAllocationTest with -XX:-DoEscapeAnalysis"
    group = "verification"
    dependsOn("compileTestKotlinJvm")
    jvmArgs("-XX:-DoEscapeAnalysis")
}

afterEvaluate {
    val jvmTestTask = tasks.named<Test>("jvmTest").get()
    tasks.named<Test>("jvmTestNoEscapeAnalysis") {
        testClassesDirs = jvmTestTask.testClassesDirs
        classpath = jvmTestTask.classpath
        javaLauncher.set(jvmTestTask.javaLauncher)
        filter { includeTestsMatching("com.ditchoom.buffer.StreamProcessorChunkAllocationTest") }
    }
    jvmTestTask.finalizedBy("jvmTestNoEscapeAnalysis")
    // A lane `check` waits for, not only a finalizer of jvmTest: the gates above pass when ANY of 8 rounds allocates 0 B, so a
    // fork whose JIT left the allocation in place can pass them; with escape analysis off the zero holds in every fork.
    tasks.named("check") { dependsOn("jvmTestNoEscapeAnalysis") }
    tasks.named<Test>("jvmJava8Test") {
        testClassesDirs = jvmTestTask.testClassesDirs
        classpath = jvmTestTask.classpath
    }
    tasks.named<Test>("lincheckTest") {
        testClassesDirs = jvmTestTask.testClassesDirs
        classpath = jvmTestTask.classpath
        filter { includeTestsMatching("*Lincheck*") }
    }
    tasks.named<Test>("jvmTest") {
        filter {
            excludeTestsMatching("*Lincheck*")
            isFailOnNoMatchingTests = false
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
        externalDocumentationLinks.register("kotlinx-coroutines") {
            url("https://kotlinlang.org/api/kotlinx.coroutines/")
            packageListUrl("https://kotlinlang.org/api/kotlinx.coroutines/package-list")
        }
        reportUndocumented.set(false)
    }
}
