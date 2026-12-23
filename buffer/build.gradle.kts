@file:OptIn(ExperimentalWasmDsl::class)

import org.gradle.api.artifacts.component.ProjectComponentIdentifier
import org.jetbrains.kotlin.gradle.ExperimentalWasmDsl
import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import org.jetbrains.kotlin.gradle.plugin.KotlinPlatformType
import org.jetbrains.kotlin.gradle.plugin.KotlinSourceSetTree
import org.jetbrains.kotlin.gradle.plugin.mpp.KotlinNativeTarget
import org.jetbrains.kotlin.konan.target.HostManager

plugins {
    alias(libs.plugins.kotlin.multiplatform)
    alias(libs.plugins.kotlin.allopen)
    alias(libs.plugins.android.library)
    alias(libs.plugins.ktlint)
    alias(libs.plugins.maven.publish)
    alias(libs.plugins.dokka)
    alias(libs.plugins.kover)
    alias(libs.plugins.kotlinx.benchmark)
    signing
}

// Required for JMH @State classes
allOpen {
    annotation("org.openjdk.jmh.annotations.State")
}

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

// simdutf - SIMD-accelerated Unicode transcoding for Linux
// CI Requirements: cmake, build-essential, gcc-aarch64-linux-gnu (for ARM64 cross-compilation)
apply(from = "gradle/simdutf.gradle.kts")

group = "com.ditchoom"
val isRunningOnGithub = System.getenv("GITHUB_REPOSITORY")?.isNotBlank() == true
val isArm64 = System.getProperty("os.arch") == "aarch64"

@Suppress("UNCHECKED_CAST")
val getNextVersion = project.extra["getNextVersion"] as (Boolean) -> Any
// Honor -Pversion so local publishes can pin a version (e.g. -Pversion=4.3.0-SNAPSHOT)
// without being clobbered by Maven Central's getNextVersion auto-increment.
if (!project.hasProperty("version") || project.version == "unspecified") {
    project.version = getNextVersion(!isRunningOnGithub).toString()
}

// Get simdutf build tasks and libs directory from simdutf.gradle.kts
@Suppress("UNCHECKED_CAST")
val buildSimdutfX64 = extra["buildSimdutfX64"] as TaskProvider<Task>

@Suppress("UNCHECKED_CAST")
val buildSimdutfArm64 = extra["buildSimdutfArm64"] as TaskProvider<Task>
val simdutfLibsDir = extra["simdutfLibsDir"] as File

repositories {
    google()
    mavenCentral()
}

kotlin {
    // Ensure consistent JDK version across all developer machines and CI
    jvmToolchain(21)

    // Suppress Beta warning for expect/actual classes (BufferMismatchHelper)
    targets.all {
        compilations.all {
            compileTaskProvider.configure {
                compilerOptions {
                    freeCompilerArgs.add("-Xexpect-actual-classes")
                }
            }
        }
    }

    // The JVM text calls are one real call under C1 (see TextExtensions.jvmCommon.kt); each parameter check the compiler
    // adds to a public function is another call C1 makes, on a path that is all of a small read. Kotlin callers cannot pass null.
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
        // Include commonTest in Android instrumented tests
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
        compilations.create("benchmark") {
            associateWith(this@jvm.compilations.getByName("main"))
        }
        // Java 21 compilation for FFM (Foreign Function & Memory) API
        compilations.create("java21") {
            compilerOptions.configure {
                jvmTarget.set(JvmTarget.JVM_21)
            }
            defaultSourceSet {
                kotlin.srcDir("src/jvm21Main/kotlin")
                dependencies {
                    // Access main compilation output for common types (Charset, ReadBuffer, etc.)
                    implementation(
                        this@jvm
                            .compilations
                            .getByName("main")
                            .output
                            .classesDirs,
                    )
                }
            }
        }
    }
    js {
        outputModuleName.set("buffer-kt")
        browser()
        // Mocha's default 2 s per test is a timing budget, not a check: suites that walk every
        // boundary case (ReadTextBoundaryTests ~0.4 s here) exceed it on a loaded CI runner. Same
        // 10 s the browser runner gets from karma.config.d.
        nodejs { testTask { useMocha { timeout = "10s" } } }
        compilations.create("benchmark") {
            associateWith(this@js.compilations.getByName("main"))
        }
    }

    wasmJs {
        browser()
        // Mocha's default 2 s per test is a timing budget, not a check: suites that walk every
        // boundary case (ReadTextBoundaryTests ~0.4 s here) exceed it on a loaded CI runner. Same
        // 10 s the browser runner gets from karma.config.d.
        nodejs { testTask { useMocha { timeout = "10s" } } }
        compilations.create("benchmark") {
            associateWith(this@wasmJs.compilations.getByName("main"))
        }
    }
    if (isRunningOnGithub) {
        // CI: register all targets for the current host OS
        if (HostManager.hostIsMac) {
            macosArm64 {
                if (isArm64) {
                    compilations.create("benchmark") {
                        associateWith(this@macosArm64.compilations.getByName("main"))
                    }
                }
            }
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
            if (isArm64) {
                macosArm64 {
                    compilations.create("benchmark") {
                        associateWith(this@macosArm64.compilations.getByName("main"))
                    }
                }
            }
        } else if (HostManager.hostIsLinux) {
            linuxX64 {
                compilations.create("benchmark") {
                    associateWith(this@linuxX64.compilations.getByName("main"))
                }
            }
            // Register linuxArm64 on local Linux dev too (was previously CI-only). K/N
            // ships an aarch64 cross-compiler; required for downstream consumers
            // (socket, mqtt) that target linuxArm64 to resolve buffer's umbrella metadata.
            linuxArm64()
        }
    }
    targets.withType<org.jetbrains.kotlin.gradle.plugin.mpp.KotlinNativeTarget>().configureEach {
        compilations.getByName("main") {
            cinterops {
                create("simd") {
                    defFile(project.file("src/nativeInterop/cinterop/simd.def"))
                }
            }
        }
    }

    // Configure simdutf for Linux targets (SIMD-accelerated Unicode transcoding)
    if (HostManager.hostIsLinux) {
        targets.matching { it.name == "linuxX64" }.configureEach {
            val target = this as KotlinNativeTarget
            val simdutfLibDir = simdutfLibsDir.resolve("linux-x64/lib")
            target.compilations["main"].cinterops {
                create("simdutf") {
                    defFile(project.file("src/nativeInterop/cinterop/simdutf.def"))
                    extraOpts("-libraryPath", simdutfLibDir.absolutePath)
                    // Only depend on simdutf build when on Linux (cmake/g++ not available on macOS)
                    if (HostManager.hostIsLinux) {
                        tasks.named(interopProcessingTaskName) {
                            dependsOn(buildSimdutfX64)
                        }
                    }
                }
            }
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
            val simdutfLibDir = simdutfLibsDir.resolve("linux-arm64/lib")
            target.compilations["main"].cinterops {
                create("simdutf") {
                    defFile(project.file("src/nativeInterop/cinterop/simdutf.def"))
                    extraOpts("-libraryPath", simdutfLibDir.absolutePath)
                    // Only depend on simdutf build when on Linux (cmake/g++ not available on macOS)
                    if (HostManager.hostIsLinux) {
                        tasks.named(interopProcessingTaskName) {
                            dependsOn(buildSimdutfArm64)
                        }
                    }
                }
            }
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

    applyDefaultHierarchyTemplate()

    sourceSets {
        // Create nonJvmMain source set shared by nativeMain and wasmJsMain
        // This contains ByteArrayBuffer which is used for managed memory on these platforms
        val nonJvmMain by creating {
            dependsOn(commonMain.get())
        }
        val nonJvmTest by creating {
            dependsOn(commonTest.get())
        }
        nativeMain {
            dependsOn(nonJvmMain)
        }
        nativeTest {
            dependsOn(nonJvmTest)
        }
        wasmJsMain {
            dependsOn(nonJvmMain)
        }
        wasmJsTest {
            dependsOn(nonJvmTest)
        }

        // Shared source set for JVM and Android (java.nio.ByteBuffer)
        val jvmCommonMain by creating {
            dependsOn(commonMain.get())
        }
        val jvmCommonTest by creating {
            dependsOn(commonTest.get())
        }
        jvmMain {
            dependsOn(jvmCommonMain)
        }
        jvmTest {
            dependsOn(jvmCommonTest)
        }
        androidMain {
            dependsOn(jvmCommonMain)
        }
        androidUnitTest {
            dependsOn(jvmCommonTest)
        }

        commonTest.dependencies {
            implementation(kotlin("test"))
            implementation(libs.kotlinx.coroutines.test)
            // Test only: pools as one more kind of buffer in the suites that run every kind.
            implementation(project(":buffer-pool"))
        }

        val androidInstrumentedTest by getting {
            dependencies {
                implementation(kotlin("test"))
                implementation(libs.androidx.test.runner)
                implementation(libs.androidx.test.rules)
                implementation(libs.androidx.test.core.ktx)
                implementation(libs.androidx.test.ext.junit)
                implementation(libs.androidx.benchmark.junit4)
            }
        }

        jvmTest.dependencies {
            // Test only: StreamProcessor over FFM buffers.
            implementation(project(":buffer-codec"))
            implementation(libs.lincheck)
        }
        // Benchmark source sets - all share the same source directory
        val jvmBenchmark by getting {
            kotlin.srcDir("src/commonBenchmark/kotlin")
            dependencies {
                implementation(libs.kotlinx.benchmark.runtime)
                implementation(project(":buffer-pool"))
            }
        }
        val jsBenchmark by getting {
            kotlin.srcDir("src/commonBenchmark/kotlin")
            dependencies {
                implementation(libs.kotlinx.benchmark.runtime)
                implementation(project(":buffer-pool"))
            }
        }
        val wasmJsBenchmark by getting {
            kotlin.srcDir("src/commonBenchmark/kotlin")
            dependencies {
                implementation(libs.kotlinx.benchmark.runtime)
                implementation(project(":buffer-pool"))
            }
        }
        if (isArm64) {
            val macosArm64Benchmark by getting {
                kotlin.srcDir("src/commonBenchmark/kotlin")
                dependencies {
                    implementation(libs.kotlinx.benchmark.runtime)
                    implementation(project(":buffer-pool"))
                }
            }
        }
        if (HostManager.hostIsLinux && !isRunningOnGithub) {
            val linuxX64Benchmark by getting {
                kotlin.srcDir("src/commonBenchmark/kotlin")
                dependencies {
                    implementation(libs.kotlinx.benchmark.runtime)
                    implementation(project(":buffer-pool"))
                }
            }
        }
    }
}

android {
    buildFeatures {
        aidl = true
    }
    compileSdk = 36
    ndkVersion = "28.2.13676358"
    defaultConfig {
        minSdk = 28
        consumerProguardFiles("consumer-rules.pro")
        testInstrumentationRunner = "androidx.benchmark.junit4.AndroidBenchmarkRunner"
        testInstrumentationRunnerArguments["androidx.benchmark.output.enable"] = "true"
        // Allow benchmarks to run on an emulator. Real timings still aren't representative
        // of physical devices, but the alternative is the runner failing every benchmark
        // assertion with "ERRORS (not suppressed): EMULATOR" — masking real test failures
        // among them. The dev contract: emulator runs are correctness checks, not perf
        // measurement. CI on a physical device drops the suppression.
        testInstrumentationRunnerArguments["androidx.benchmark.suppressErrors"] = "EMULATOR,LOW-BATTERY"
        externalNativeBuild {
            cmake {
                cppFlags("-std=c++17")
            }
        }
    }
    namespace = "com.ditchoom.buffer"

    externalNativeBuild {
        cmake {
            path = file("src/androidMain/cpp/CMakeLists.txt")
            version = "3.22.1"
        }
    }

    // Use Java 1.8 for Android to maintain maximum compatibility
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_1_8
        targetCompatibility = JavaVersion.VERSION_1_8
    }

    buildTypes {
        create("benchmark") {
            initWith(getByName("release"))
            signingConfig = signingConfigs.getByName("debug")
            isMinifyEnabled = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-benchmark.pro",
            )
            matchingFallbacks += listOf("release")
        }
    }
    testBuildType = "benchmark"

    @Suppress("UnstableApiUsage")
    testOptions {
        targetSdk = 36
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
val artifactName: String by project
val libraryDescription: String by project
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

    coordinates(publishedGroupId, artifactName, project.version.toString())

    pom {
        name.set(libraryName)
        description.set(libraryDescription)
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

// The instrumented tests run on :buffer as R8 shrinks it alone, beside modules that were compiled against the unshrunk classes. That is two
// builds in one program, which no compiler checks, and a class that does not link is found by the first test on a device. This looks at the
// same classes without one (scripts/ClassLinkCheck.java, self-tested by .github/scripts/tests/class-link.test.sh).
val checkBenchmarkTestClassesLink by tasks.registering(Exec::class) {
    group = "verification"
    description = "Fails when a class of the instrumented tests' APK does not link against the shrunk :buffer"
    val shrunk = tasks.named("minifyBenchmarkWithR8").map { it.outputs.files.filter { f -> f.name == "shrunkClasses.jar" } }
    val beside =
        configurations.named("benchmarkAndroidTestRuntimeClasspath").map { classpath ->
            classpath.incoming
                .artifactView {
                    attributes.attribute(Attribute.of("artifactType", String::class.java), "android-classes-jar")
                    componentFilter { it !is ProjectComponentIdentifier || it.projectPath != ":buffer" }
                }.files
        }
    inputs.files(shrunk, beside)
    outputs.upToDateWhen { false }
    workingDir = rootProject.layout.projectDirectory.asFile
    val androidJar = androidComponents.sdkComponents.bootClasspath.map { it.first().asFile.path }
    commandLine("java", "scripts/ClassLinkCheck.java")
    argumentProviders.add {
        check(shrunk.get().files.size == 1) { "R8's output is not where it was: ${shrunk.get().files}" }
        listOf("--android", androidJar.get()) + (shrunk.get().files + beside.get().files).map { it.path }
    }
}
tasks.matching { it.name == "connectedBenchmarkAndroidTest" }.configureEach { dependsOn(checkBenchmarkTestClassesLink) }

// kotlinx-benchmark configuration
benchmark {
    targets {
        register("jvmBenchmark")
        register("jsBenchmark")
        register("wasmJsBenchmark")
        if (HostManager.hostIsLinux && !isRunningOnGithub) {
            register("linuxX64Benchmark")
        }
        if (isArm64) {
            register("macosArm64Benchmark")
        }
    }
    configurations {
        register("withNativeAddress") {
            warmups = 3
            iterations = 5
            iterationTime = 500
            iterationTimeUnit = "ms"
            include("WithNativeAddress")
        }
        register("quick") {
            warmups = 1
            iterations = 1
            iterationTime = 100
            iterationTimeUnit = "ms"
            include("largeBufferOperations")
        }
        register("moveCompact") {
            warmups = 3
            iterations = 5
            iterationTime = 500
            iterationTimeUnit = "ms"
            include("MoveCompact")
        }
        register("refcount") {
            warmups = 3
            iterations = 5
            iterationTime = 500
            iterationTimeUnit = "ms"
            include("PooledRefCount")
        }
        register("pool") {
            warmups = 3
            iterations = 5
            iterationTime = 500
            iterationTimeUnit = "ms"
            include("PoolChurn")
        }
        register("largeSizeClassChurn") {
            warmups = 3
            iterations = 5
            iterationTime = 500
            iterationTimeUnit = "ms"
            include("LargeSizeClassChurn")
        }
        register("subset") {
            warmups = 2
            iterations = 3
            iterationTime = 500
            iterationTimeUnit = "ms"
            include("allocate.*")
        }
        register("nativeSafe") {
            warmups = 3
            iterations = 5
            exclude(".*sliceBuffer.*")
        }
        register("bulk") {
            warmups = 3
            iterations = 5
            iterationTime = 1000
            iterationTimeUnit = "ms"
            include("BulkOperations")
        }
        // Text conformance A/B: charAt profile polluted, decode/stream/encode matrix (ConformanceTextBenchmark).
        // A ReadView against slice() for readText and write-into at 16 B / 1 KiB / 64 KiB (ReadViewBenchmark).
        register("readView") {
            warmups = 3
            iterations = 5
            iterationTime = 500
            iterationTimeUnit = "ms"
            include("ReadViewBenchmark")
        }
        register("conformance") {
            warmups = 3
            iterations = 5
            iterationTime = 500
            iterationTimeUnit = "ms"
            include("ConformanceTextBenchmark")
        }
        // UTF-8 decode at 16 B / 256 B / 4 KiB / 64 KiB, ASCII and non-ASCII (TextReadSizesBenchmark).
        register("textsizes") {
            warmups = 3
            iterations = 5
            iterationTime = 500
            iterationTimeUnit = "ms"
            include("TextReadSizesBenchmark")
        }
        register("streaming") {
            warmups = 3
            iterations = 5
            iterationTime = 1000
            iterationTimeUnit = "ms"
            include("StreamingStringDecoder")
        }
        register("string") {
            warmups = 3
            iterations = 5
            iterationTime = 1000
            iterationTimeUnit = "ms"
            include("(WriteString|WriteText|ReadString|ReadText|Utf8Length)")
        }
        // writeText vs writeString A/B: identical measurement params, only the encode entry differs.
        register("writeText") {
            warmups = 3
            iterations = 5
            iterationTime = 1000
            iterationTimeUnit = "ms"
            include("(WriteString|WriteText|ReadString|ReadText)Benchmark")
        }
        register("wrapped") {
            warmups = 5
            iterations = 8
            iterationTime = 1000
            iterationTimeUnit = "ms"
            include("WrappedWriteText")
        }
        register("codec") {
            warmups = 5
            iterations = 10
            iterationTime = 1000
            iterationTimeUnit = "ms"
            include("HexBenchmark\\.(to|from)HexString.*")
        }
        // wasmJs allocate/release cost: bump-pointer rewind vs free-list reuse vs bump-only.
        register("wasmAllocator") {
            warmups = 3
            iterations = 5
            iterationTime = 500
            iterationTimeUnit = "ms"
            include("WasmAllocatorBenchmark")
        }
        // Fast configuration for WASM - runs only key benchmarks to avoid long run times
        register("wasmFast") {
            warmups = 2
            iterations = 2
            include("BufferBaseline")
        }
        // Members-to-extensions A/B: the moved hot sites plus hex, identical parameters on every target.
        register("b1") {
            warmups = 5
            iterations = 8
            iterationTime = 500
            iterationTimeUnit = "ms"
            include("(B1Extension|HexBenchmark\\.(encode|decode)Primitive|HexBenchmark\\.(to|from)HexStringDirect)")
        }
        // UTF-8 text off the vtable A/B: the same four string benchmarks on every target.
        register("b1c") {
            warmups = 5
            iterations = 8
            iterationTime = 500
            iterationTimeUnit = "ms"
            include("(ReadString|WriteString|ReadText|WriteText)Benchmark\\.(ascii|cjk|emoji)(Small|Large)")
        }
        register("securePool") {
            warmups = 3
            iterations = 5
            iterationTime = 500
            iterationTimeUnit = "ms"
            include("SecurePool")
        }
    }
}

// Multi-release JAR: Java 17 classes, and the FFM ones a JDK 21+ loads instead
tasks.named<Jar>("jvmJar") {
    manifest {
        attributes("Multi-Release" to "true")
    }
    // Include Java 21 classes in META-INF/versions/21/
    into("META-INF/versions/21") {
        from(
            kotlin
                .jvm()
                .compilations["java21"]
                .output
                .allOutputs,
        )
    }
}

// Add Java 21 compilation output to JVM test classpath so FfmBufferTest can reference FfmBuffer directly
kotlin
    .jvm()
    .compilations
    .getByName("test") {
        val java21Output =
            kotlin
                .jvm()
                .compilations["java21"]
                .output
                .classesDirs
        compileDependencyFiles += java21Output
        runtimeDependencyFiles += java21Output
    }

// jvmFfmTest: runs ALL JVM tests with the java21 classes first on the classpath, the order a
// JDK 21 resolves the multi-release JAR in. This makes BufferFactoryJvm from jvm21Main shadow
// jvmMain's version (BufferFactory.Default.allocate() returns FfmBuffer instead of
// DirectJvmBuffer).
// Configured in afterEvaluate so jvmTest's classpath is fully resolved by all plugins.
tasks.register<Test>("jvmFfmTest") {
    description = "Runs JVM tests with FFM-backed BufferFactory (Java 21+)"
    group = "verification"
}

afterEvaluate {
    tasks.named<Test>("jvmFfmTest") {
        val jvmTestTask = tasks.named<Test>("jvmTest").get()
        // Depend on test class compilation, not on jvmTest execution
        dependsOn("compileTestKotlinJvm", "compileJava21KotlinJvm")
        // ByteBufferOwnsMemoryTest checks that this lane really runs the FFM classes.
        systemProperty("buffer.test.lane", "ffm")
        testClassesDirs = jvmTestTask.testClassesDirs
        val compilations = kotlin.jvm().compilations
        val java21Output = compilations["java21"].output.classesDirs
        classpath = java21Output + jvmTestTask.classpath
        // -PjvmTestLauncher=25 runs the lane on that JDK. From JDK 23 the lane also DENIES sun.misc.Unsafe's memory-access methods
        // (JEP 471/498): the multi-release tier must not call one, so a call fails the test that made it.
        providers.gradleProperty("jvmTestLauncher").orNull?.let { version ->
            javaLauncher.set(
                project.extensions.getByType<JavaToolchainService>().launcherFor {
                    languageVersion.set(JavaLanguageVersion.of(version.toInt()))
                },
            )
        }
        if (javaLauncher
                .get()
                .metadata.languageVersion
                .asInt() >= 23
        ) {
            jvmArgs("--sun-misc-unsafe-memory-access=deny")
        }
    }
}

// Model checking in its own task, so jvmTest stays quick; no coverage agent may be attached to it (Lincheck then
// explores nothing and passes: see :buffer-pool's LincheckHarnessProbe). jvmTest and jvmFfmTest leave *Lincheck* out.
tasks.register<Test>("lincheckTest") {
    description = "Model checks concurrent data structures with Lincheck"
    group = "verification"
    dependsOn("compileTestKotlinJvm")
    testLogging { events("started", "failed") }
}

afterEvaluate {
    val jvmTestTask = tasks.named<Test>("jvmTest").get()
    tasks.named<Test>("lincheckTest") {
        testClassesDirs = jvmTestTask.testClassesDirs
        classpath = jvmTestTask.classpath
        jvmArgs("-Djdk.util.jar.enableMultiRelease=false")
        filter { includeTestsMatching("*Lincheck*") }
    }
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

// Fix: Kotlin metadata compilation for intermediate source sets (appleMain, nativeMain, etc.)
// doesn't include per-target cinterop klibs, causing "Unresolved reference 'cinterop'" errors.
// Add a representative cinterop klib to the metadata compilation classpath. All targets produce
// the same API from the same .def file, so any target's klib works for type resolution.
// Also fix: kotlinx-benchmark's NativeSourceGeneratorWorker doesn't include cinterop klibs
// in its inputDependencies, causing KLIB resolution to fail. Add them explicitly.
// Also fix: the benchmark executable link task doesn't include cinterop klibs,
// causing IrLinkageError at runtime for cinterop functions.
afterEvaluate {
    // Determine which target's cinterop klib to use for metadata compilation
    val metadataCinteropTarget =
        when {
            isArm64 -> "macosArm64"
            else -> "linuxX64"
        }
    val metadataCinteropKlib =
        project.file(
            "${project.layout.buildDirectory.get()}/classes/kotlin/$metadataCinteropTarget/main/cinterop/buffer-cinterop-simd",
        )
    val metadataCinteropTaskName = "cinteropSimd${metadataCinteropTarget.replaceFirstChar { it.uppercase() }}"

    // Add cinterop klib to intermediate source set metadata compilation tasks
    tasks
        .matching {
            it.name.startsWith("compile") && it.name.endsWith("KotlinMetadata")
        }.configureEach {
            dependsOn(metadataCinteropTaskName)
            if (this is org.jetbrains.kotlin.gradle.tasks.AbstractKotlinCompileTool<*>) {
                libraries.from(metadataCinteropKlib)
            }
        }
    // Disable cross-platform metadata compilation tasks that can't resolve on the current host.
    // CPointer arithmetic in linuxMain can't compile to metadata on macOS and vice versa.
    val isLinux = HostManager.hostIsLinux
    val isMacOs = HostManager.hostIsMac
    tasks
        .matching {
            it.name.endsWith("KotlinMetadata") &&
                (
                    (!isLinux && it.name.contains("Linux", ignoreCase = true)) ||
                        (
                            !isMacOs &&
                                (
                                    it.name.contains("Apple", ignoreCase = true) ||
                                        it.name.contains("Ios", ignoreCase = true) ||
                                        it.name.contains("Macos", ignoreCase = true) ||
                                        it.name.contains("Tvos", ignoreCase = true) ||
                                        it.name.contains("Watchos", ignoreCase = true)
                                )
                        )
                )
        }.configureEach {
            enabled = false
        }
    tasks.withType(kotlinx.benchmark.gradle.NativeSourceGeneratorTask::class.java).configureEach {
        val gradleTarget = name.substringBefore("Benchmark")
        val cinteropKlibs =
            listOf("simd", "simdutf").map {
                project.file(
                    "${project.layout.buildDirectory.get()}/classes/kotlin/$gradleTarget/main/cinterop/buffer-cinterop-$it",
                )
            }
        inputDependencies = inputDependencies + project.files(cinteropKlibs)
    }
    tasks.withType(org.jetbrains.kotlin.gradle.tasks.KotlinNativeLink::class.java).configureEach {
        if (name.contains("BenchmarkBenchmark")) {
            val targetName =
                when {
                    name.contains("MacosArm64", ignoreCase = true) -> "macosArm64"
                    name.contains("LinuxX64", ignoreCase = true) -> "linuxX64"
                    name.contains("LinuxArm64", ignoreCase = true) -> "linuxArm64"
                    else -> return@configureEach
                }
            val cinteropKlibs =
                listOf("simd", "simdutf").map {
                    project.file(
                        "${project.layout.buildDirectory.get()}/classes/kotlin/$targetName/main/cinterop/buffer-cinterop-$it",
                    )
                }
            libraries.from(cinteropKlibs)
        }
    }
}

// The chain benchmarks turn knobs that are internal to :buffer-pool.
tasks
    .withType<org.jetbrains.kotlin.gradle.tasks.KotlinCompile>()
    .matching { it.name == "compileBenchmarkKotlinJvm" || it.name == "compileBenchmarkAndroidTestKotlinAndroid" }
    .configureEach { friendPaths.from(libraries.filter { "buffer-pool" in it.path }) }

tasks.register("nextVersion") {
    println(getNextVersion(false))
}

// The host tests of the Android sources run on the classes as compiled: what R8 makes of them is for a device (HotSpot refuses to verify it).
tasks.withType<Test>().matching { it.name == "testBenchmarkUnitTest" }.configureEach {
    val compiled = tasks.named<org.jetbrains.kotlin.gradle.tasks.KotlinCompile>("compileBenchmarkKotlinAndroid")
    val classes = files(compiled.flatMap { it.destinationDirectory })
    inputs.files(classes)
    doFirst { classpath = classes + classpath }
}

// Allow reflective access to internal JDK fields:
// - java.nio: DirectBufferAddressHelper accesses Buffer.address field
// - jdk.internal.misc: UnsafeMemory accesses sun.misc.Unsafe
tasks.withType<Test>().configureEach {
    val isBenchmark = name.contains("benchmark", ignoreCase = true)
    jvmArgs(
        "--add-opens=java.base/java.nio=ALL-UNNAMED",
    )
    if (!isBenchmark) {
        jvmArgs("-ea")
    }
    // Extra test-JVM flags, e.g. -PbufferTestJvmArgs=-XX:TieredStopAtLevel=1 to run the allocation
    // gates with C1 only (no escape analysis to hide an allocation).
    providers.gradleProperty("bufferTestJvmArgs").orNull?.let { jvmArgs(it.split(' ')) }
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

// Raw JMH entry over the JVM benchmark build, for profilers kotlinx-benchmark does not expose
// (-prof gc for bytes allocated per op). Example:
//   ./gradlew :buffer:jmh -PjmhArgs="Chain.*Benchmark -f 2 -wi 3 -i 5 -prof gc -rf json -rff out.json"
tasks.register<JavaExec>("jmh") {
    group = "benchmark"
    dependsOn("jvmBenchmarkBenchmarkJar")
    val benchmark = kotlin.jvm().compilations.getByName("benchmark")
    dependsOn("compileJava21KotlinJvm")
    // java21 classes first, as in jvmFfmTest: on JDK 21+ BufferFactory.Default is then FFM-backed,
    // what the multi-release jar gives users there.
    classpath =
        kotlin
            .jvm()
            .compilations["java21"]
            .output
            .classesDirs +
        files(tasks.named("jvmBenchmarkBenchmarkJar").map { it.outputs.files }) +
        benchmark.runtimeDependencyFiles!!
    mainClass.set(project.findProperty("jmhMain") as String? ?: "org.openjdk.jmh.Main")
    args = (project.findProperty("jmhArgs") as String?)?.split(" ")?.filter { it.isNotBlank() } ?: emptyList()
    // JMH takes a machine-wide lock; -PjmhIgnoreLock runs beside another agent's JMH (report the spread).
    if (project.hasProperty("jmhIgnoreLock")) systemProperty("jmh.ignoreLock", "true")
}

// The runtime graph of the published library is the Kotlin standard library and nothing else. Fails on any other
// component, this repo's own modules included, in any main-source-set runtime graph, so a new dependency cannot
// arrive unnoticed.
tasks.register("verifyRuntimeGraph") {
    group = "verification"
    description = "Fails if any main runtime graph of :buffer has a dependency beyond kotlin-stdlib."
    val mainGraphs = Regex("^(jvm|release|js|wasmJs|ios|macos|tvos|watchos|linux)\\w*(RuntimeClasspath|CompileKlibraries)$")
    val skipped = Regex("Test|Benchmark|Android")
    val graphs =
        configurations
            .filter { it.isCanBeResolved && mainGraphs.matches(it.name) && !skipped.containsMatchIn(it.name) }
            .map { config ->
                config.name to
                    provider {
                        config.incoming.resolutionResult.allComponents
                            .filter { it != config.incoming.resolutionResult.root }
                            .mapNotNull { it.moduleVersion }
                            .map { "${it.group}:${it.name}" }
                            .sorted()
                    }
            }
    doLast {
        val violations = mutableListOf<String>()
        graphs.forEach { (name, components) ->
            components.get().forEach { module ->
                val allowed =
                    module.startsWith("org.jetbrains.kotlin:kotlin-stdlib") ||
                        // kotlin-dom-api-compat is added by the Kotlin/JS plugin itself
                        module == "org.jetbrains.kotlin:kotlin-dom-api-compat" ||
                        module == "org.jetbrains:annotations"
                if (!allowed) violations += "$name: $module"
            }
        }
        check(graphs.isNotEmpty()) { "verifyRuntimeGraph found no runtime graph to check; its configuration filter is stale." }
        check(violations.isEmpty()) {
            "A runtime dependency beyond kotlin-stdlib reached :buffer:\n" +
                violations.joinToString("\n") { "  $it" }
        }
        println("verifyRuntimeGraph: ${graphs.size} graphs checked (${graphs.joinToString { it.first }})")
    }
}

tasks.named("check") { dependsOn("verifyRuntimeGraph") }
