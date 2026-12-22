@file:OptIn(ExperimentalWasmDsl::class)

import org.jetbrains.kotlin.gradle.ExperimentalWasmDsl
import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import org.jetbrains.kotlin.konan.target.HostManager

plugins {
    alias(libs.plugins.kotlin.multiplatform)
    alias(libs.plugins.ksp)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.ktlint)
    alias(libs.plugins.kotlinx.benchmark)
    alias(libs.plugins.kotlin.allopen)
}

// Required for JMH @State classes
allOpen {
    annotation("org.openjdk.jmh.annotations.State")
}

group = "com.ditchoom"

// Mirror :buffer-codec: on CI, expand
// the native target list so consumers can resolve this module's variants
// for every target they declare. Any module whose commonTest depends on this
// module, and its iOS / tvOS / watchOS test compilations otherwise fail
// with `No matching variant of project :buffer-codec-test was found`.
val isRunningOnGithub = System.getenv("GITHUB_REPOSITORY")?.isNotBlank() == true

repositories {
    google()
    mavenCentral()
}

kotlin {
    jvmToolchain(21)

    jvm {
        compilerOptions.jvmTarget.set(JvmTarget.JVM_1_8)
        compilations.create("benchmark") {
            associateWith(this@jvm.compilations.getByName("main"))
        }
    }
    js {
        browser()
        // Mocha's default 2 s per test is a timing budget, not a check: suites that walk every
        // boundary case (ReadTextBoundaryTests ~0.4 s here) exceed it on a loaded CI runner. Same
        // 10 s the browser runner gets from karma.config.d.
        nodejs { testTask { useMocha { timeout = "10s" } } }
    }
    wasmJs {
        browser()
        // Mocha's default 2 s per test is a timing budget, not a check: suites that walk every
        // boundary case (ReadTextBoundaryTests ~0.4 s here) exceed it on a loaded CI runner. Same
        // 10 s the browser runner gets from karma.config.d.
        nodejs { testTask { useMocha { timeout = "10s" } } }
    }
    if (isRunningOnGithub) {
        // CI: register the same Apple / Linux target list that downstream
        // consumers (the modules that depend on it) declare.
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
            linuxX64 {
                compilations.create("benchmark") {
                    associateWith(this@linuxX64.compilations.getByName("main"))
                }
            }
            linuxArm64()
        }
    } else {
        if (HostManager.hostIsMac) {
            val osArch = System.getProperty("os.arch")
            if (osArch == "aarch64") macosArm64()
        } else if (HostManager.hostIsLinux) {
            linuxX64 {
                compilations.create("benchmark") {
                    associateWith(this@linuxX64.compilations.getByName("main"))
                }
            }
            // Register linuxArm64 on local Linux dev too, matching every other module here.
            // A dependent module's tests depend on this module, and it declares linuxArm64 locally — so
            // without this, a local `./gradlew build` fails resolving :buffer-codec-test for
            // a dependent's compileTestKotlinLinuxArm64 while CI (where both declare it) passes.
            linuxArm64()
        }
    }

    applyDefaultHierarchyTemplate()
    sourceSets {
        commonMain.dependencies {
            implementation(project(":buffer"))
            implementation(project(":buffer-text"))
            implementation(project(":buffer-codec"))
            // The topic-id-plus-JSON-body envelope example (protocols/outside) uses the real Json.codec().
            implementation(project(":buffer-codec-kotlinx-serialization"))
        }
        commonTest.dependencies {
            implementation(kotlin("test"))
            implementation(libs.kotlinx.coroutines.test)
        }
        // Dogfood the wire-compat gate (SCHEMA_DRIFT.md, step 4): the JVM test target reuses the
        // real schema parser + drift classifier to compare the generated descriptor against a
        // committed baseline. The Gradle plugin itself can't be self-applied in this same build
        // (Gradle forbids buildscript project dependencies), so the gate runs as a jvmTest instead;
        // the plugin's task wiring is covered by buffer-codec-gradle-plugin's TestKit tests.
        jvmTest.dependencies {
            implementation(project(":buffer-codec-schema"))
            // LentApiSurfaceTest dumps public APIs exactly as the binary-compatibility-validator does.
            implementation(libs.binary.compatibility.validator.api)
            implementation(libs.kotlin.metadata.jvm)
            implementation(libs.asm.tree)
        }
        // Benchmark source sets - all share the same source directory
        val jvmBenchmark by getting {
            kotlin.srcDir("src/commonBenchmark/kotlin")
            kotlin.srcDir("src/jvmLentBench/kotlin")
            dependencies {
                implementation(libs.kotlinx.benchmark.runtime)
            }
        }
        if (HostManager.hostIsLinux) {
            val linuxX64Benchmark by getting {
                kotlin.srcDir("src/commonBenchmark/kotlin")
                dependencies {
                    implementation(libs.kotlinx.benchmark.runtime)
                }
            }
        }
    }
}

// kotlinx-benchmark configuration (mirrors the other modules)
benchmark {
    targets {
        register("jvmBenchmark")
        if (HostManager.hostIsLinux) {
            register("linuxX64Benchmark")
        }
    }
    configurations {
        named("main") {
            warmups = 3
            iterations = 5
            iterationTime = 1000
            iterationTimeUnit = "ms"
        }
        register("quick") {
            warmups = 1
            iterations = 2
            iterationTime = 500
            iterationTimeUnit = "ms"
        }
    }
}

// Run KSP once on the common metadata compilation so generated codecs land
// in commonMain and every target compilation sees the same symbols. This is
// the KSP2 common-multiplatform shape; per-target KSP runs would scatter
// generated sources across `jvmMain`/`jsMain`/etc. and break references
// from commonMain (e.g., `WavFmtChunkCodec` → `WavFmtBodyCodec`) and from
// commonTest.
dependencies {
    add("kspCommonMainMetadata", project(":buffer-codec-processor"))
    add("kspCommonMainMetadata", project(":buffer-codec"))
}

kotlin.sourceSets.named("commonMain") {
    kotlin.srcDir("build/generated/ksp/metadata/commonMain/kotlin")
}

tasks.withType<org.jetbrains.kotlin.gradle.tasks.KotlinCompilationTask<*>>().configureEach {
    if (name != "kspCommonMainKotlinMetadata") {
        dependsOn("kspCommonMainKotlinMetadata")
    }
}

// The per-target KSP tasks (kspKotlinJvm, kspKotlinJs, ...) also read that commonMain srcDir. Since KSP 2.3.13 they are
// no longer KotlinCompilationTasks, so the block above misses them and Gradle 9.9 fails the build on the implicit
// dependency. Order them after the common metadata run explicitly.
tasks
    .matching { it.name.startsWith("kspKotlin") }
    .configureEach { dependsOn("kspCommonMainKotlinMetadata") }

ktlint {
    verbose.set(true)
    outputToConsole.set(true)
    filter {
        exclude("**/generated/**")
        exclude("**/build/**")
        exclude("**/codec-snapshots/**")
        exclude {
            it.file.path.contains("/generated/") ||
                it.file.path.contains("/build/") ||
                it.file.path.contains("/codec-snapshots/")
        }
    }
}

// `commonMain` includes the KSP-generated `build/generated/ksp/metadata/commonMain/kotlin`
// srcDir (see above). Ktlint filters those files out of the actual lint pass, but Gradle
// still sees the task as reading from a directory written by `kspCommonMainKotlinMetadata`
// and reports an implicit-dependency validation error. Declare the dependency explicitly.
tasks
    .matching {
        it.name == "runKtlintCheckOverCommonMainSourceSet" ||
            it.name == "runKtlintFormatOverCommonMainSourceSet"
    }.configureEach {
        dependsOn("kspCommonMainKotlinMetadata")
    }

// The allocation test again with escape analysis off: a zero there holds by construction,
// not because C2 scalar-replaced a box. Runs after every jvmTest, so CI's jvm lane covers it.
val jvmTestNoEscapeAnalysis by tasks.registering(Test::class) {
    description = "FrameSizeAllocationTest, PackedAllocationTest and OutsideAllocationTest with -XX:-DoEscapeAnalysis"
    group = "verification"
    val jvmTest = tasks.named<Test>("jvmTest").get()
    testClassesDirs = jvmTest.testClassesDirs
    classpath = jvmTest.classpath
    javaLauncher.set(jvmTest.javaLauncher)
    jvmArgs("-XX:-UseTLAB", "-XX:-DoEscapeAnalysis")
    filter {
        includeTestsMatching("com.ditchoom.buffer.codec.test.alloc.FrameSizeAllocationTest")
        includeTestsMatching("com.ditchoom.buffer.codec.test.alloc.PackedAllocationTest")
        includeTestsMatching("com.ditchoom.buffer.codec.test.alloc.OutsideAllocationTest")
    }
}
tasks.named<Test>("jvmTest") { finalizedBy(jvmTestNoEscapeAnalysis) }
// check waits for the lane itself, so a gate that passes only where C2 scalar-replaced a box cannot go green.
tasks.named("check") { dependsOn(jvmTestNoEscapeAnalysis) }

// JVM tests use JFR allocation tracking (see SimpleHeaderAllocationTest) to
// enforce Locked Decision row 16: zero `[B` allocations attributable to the
// codec on JVM. Disabling TLAB makes every allocation flow through
// `jdk.ObjectAllocationOutsideTLAB`, which is reported per-allocation rather
// than per-TLAB-rotation — without this, byte[] allocations that fit inside
// an existing TLAB never trigger an event and the assertion is non-deterministic.
tasks.named<Test>("jvmTest") {
    jvmArgs("-XX:-UseTLAB")
    // Extra test-JVM flags, e.g. -PcodecTestJvmArgs=-XX:TieredStopAtLevel=1 to run the allocation
    // gates with C1 only (no escape analysis to hide an allocation).
    providers.gradleProperty("codecTestJvmArgs").orNull?.let { jvmArgs(it.split(' ')) }
    // CodecSnapshotTest reads KSP-generated output and compares against
    // the checked-in baseline tree. Hand it the two roots so the test does
    // not need build-time path knowledge.
    systemProperty(
        "codec.snapshot.generated",
        layout.buildDirectory
            .dir("generated/ksp/metadata/commonMain/kotlin")
            .get()
            .asFile.absolutePath,
    )
    systemProperty(
        "codec.snapshot.baseline",
        layout.projectDirectory
            .dir("codec-snapshots")
            .asFile.absolutePath,
    )
    // Forward the regen flag from the gradle command line into the test JVM.
    systemProperty(
        "update.snapshots",
        providers.systemProperty("update.snapshots").getOrElse("false"),
    )
    // LentApiSurfaceTest and LentOracleDriftTest: the committed hand-written mqtt b9134f6 baselines and the oracle copy.
    systemProperty(
        "lent.baseline",
        layout.projectDirectory
            .dir("src/jvmTest/lent-baseline")
            .asFile.absolutePath,
    )
    systemProperty(
        "lent.oracle",
        layout.projectDirectory
            .dir("src/commonMain/kotlin/com/ditchoom/buffer/codec/test/lent/mqtt")
            .asFile.absolutePath,
    )
    // Wire-compat gate (CodecSchemaDriftGateTest): the freshly-generated aggregate descriptor and
    // the committed baseline. Shares the `update.snapshots` flag to re-accept the baseline.
    systemProperty(
        "codec.schema.generated",
        layout.buildDirectory
            .file("generated/ksp/metadata/commonMain/resources/codec-schema.txt")
            .get()
            .asFile.absolutePath,
    )
    systemProperty(
        "codec.schema.baseline",
        layout.projectDirectory
            .file("src/codecSchema/codec-schema.txt")
            .asFile.absolutePath,
    )
}

// Generated lent-head codecs against the hand-written oracle and a floor, interleaved:
// ./gradlew :buffer-codec-test:lentBench [-PlentBenchArgs="rounds=21 only=PUBLISH mode=both|mixed|isolated"]
tasks.register<JavaExec>("lentBench") {
    val benchmark = kotlin.jvm().compilations.getByName("benchmark")
    dependsOn(benchmark.compileTaskProvider)
    classpath = files(benchmark.output.allOutputs, benchmark.runtimeDependencyFiles)
    mainClass.set("com.ditchoom.buffer.codec.test.lent.bench.LentBenchKt")
    javaLauncher.set(javaToolchains.launcherFor { languageVersion.set(JavaLanguageVersion.of(25)) })
    providers.gradleProperty("lentBenchArgs").orNull?.let { args(it.split(' ')) }
}

// The same benchmark as a directory to run on another machine: java -cp 'lentbench/*' ...LentBenchKt
tasks.register<Sync>("lentBenchDir") {
    val benchmark = kotlin.jvm().compilations.getByName("benchmark")
    dependsOn(benchmark.compileTaskProvider)
    from(benchmark.runtimeDependencyFiles.filter { it.name.endsWith(".jar") })
    from(benchmark.output.allOutputs.filter { it.isDirectory }) { into("classes") }
    from(benchmark.runtimeDependencyFiles.filter { it.isDirectory }) { into("classes") }
    into(layout.buildDirectory.dir("lentbench"))
}
