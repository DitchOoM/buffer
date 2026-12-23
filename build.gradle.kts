import org.gradle.api.attributes.java.TargetJvmVersion

// Root build file for multi-module buffer project.
// Module-specific configuration is in buffer/build.gradle.kts, buffer-compression/build.gradle.kts,
// buffer-codec/build.gradle.kts, buffer-codec-processor/build.gradle.kts,
// and buffer-codec-test/build.gradle.kts

plugins {
    alias(libs.plugins.kotlin.multiplatform) apply false
    alias(libs.plugins.kotlin.allopen) apply false
    alias(libs.plugins.android.library) apply false
    alias(libs.plugins.ktlint) apply false
    alias(libs.plugins.maven.publish) apply false
    alias(libs.plugins.dokka) apply false
    alias(libs.plugins.kotlinx.benchmark) apply false
    // Applied (apply false here) so every module can pull it in via the allprojects block below.
    // detekt is the only static analyzer that sees the Kotlin/Native (appleMain, linuxMain) and
    // JS/WASM source sets — CodeQL's java-kotlin extractor only traces JVM bytecode, so detekt
    // fills the multiplatform coverage gap. Run non-blocking with committed per-module baselines.
    alias(libs.plugins.detekt) apply false
}

// ---- detekt: multiplatform static analysis (non-blocking; see .github/workflows/detekt.yaml) ----
// Applied to every project so each module gets its own `detekt` / `detektBaseline` task that
// covers commonMain + every platform actual (appleMain, linuxMain, jsMain, wasmJsMain,
// androidMain, jvmMain). The root `detektAll` aggregate fans out to all of them.
// Findings are surfaced, not enforced: the CI run is non-blocking and committed per-module
// baselines (<module>/config/detekt/baseline.xml) suppress existing findings so only NEW
// issues show up. Regenerate with `./gradlew detektBaseline`.
allprojects {
    apply(plugin = "dev.detekt")

    extensions.configure<dev.detekt.gradle.extensions.DetektExtension> {
        // Apply detekt's bundled default ruleset (no custom config file needed for the rollout).
        buildUponDefaultConfig.set(true)
        // Suppress all findings recorded at rollout time; new findings still surface.
        baseline.set(layout.projectDirectory.file("config/detekt/baseline.xml"))
        parallel.set(true)
        // The CI workflow is already non-blocking (continue-on-error), but keep the task from
        // red-failing local `./gradlew detekt` runs on pre-existing findings too.
        ignoreFailures.set(true)
        // detekt's default source roots are the JVM layout (src/main/kotlin, src/test/kotlin),
        // which a Kotlin Multiplatform module does NOT use — its sources live under
        // src/<sourceSet>/kotlin (commonMain, appleMain, linuxMain, jsMain, wasmJsMain, ...).
        // Point detekt at every existing src/*/kotlin dir so the analysis actually covers the
        // Native/JS/WASM actuals that CodeQL can't see. This is what makes detekt the
        // multiplatform-coverage tool here. Missing dirs are ignored by detekt at runtime.
        val ktSourceRoots = layout.projectDirectory.dir("src").asFile
            .listFiles { f -> f.isDirectory }
            ?.map { layout.projectDirectory.dir("src/${it.name}/kotlin") }
            ?: emptyList()
        if (ktSourceRoots.isNotEmpty()) {
            source.setFrom(ktSourceRoots)
        }
    }
}

// ---- ktlint x kotlinx-benchmark: declare the generated-source edge --------------------------
// kotlinx-benchmark writes generated sources into build/benchmarks/<target>/sources, and the ktlint
// task for that source set reads them. Gradle sees one task consuming another's output with no
// declared edge and fails with an implicit-dependency validation error. It only fires when both
// tasks land in the same graph (`./gradlew build`), which is why a bare `ktlintCheck` never
// surfaced it. `mustRunAfter` rather than `dependsOn` so linting on its own does not force
// benchmark code generation. Same class of fix as the KSP one in buffer-codec-test.
allprojects {
    plugins.withId("org.jlleitschuh.gradle.ktlint") {
        val benchmarkGenerators = tasks.matching { it.name.endsWith("BenchmarkGenerate") }
        tasks
            .matching { it.name.startsWith("runKtlint") && it.name.contains("Benchmark") }
            .configureEach { mustRunAfter(benchmarkGenerators) }
    }
}

// ---- the Linux sources are linted on every host ----------------------------------------------
// The ktlint plugin makes a task per source set, and only a Linux host has linuxMain and linuxTest here. On any other host
// `ktlintCheck` says nothing about them, so a style error in them came to light in CI. This runs the plugin's own ktlint over them.
if (!org.jetbrains.kotlin.konan.target.HostManager.hostIsLinux) {
    subprojects {
        plugins.withId("org.jlleitschuh.gradle.ktlint") {
            // The version of the plugin itself. Its own configuration leaves out what the command line needs.
            val ktlintCommandLine =
                configurations.create("ktlintCommandLine") {
                    isCanBeConsumed = false
                    attributes { attribute(Bundling.BUNDLING_ATTRIBUTE, objects.named(Bundling::class, Bundling.SHADOWED)) }
                    defaultDependencies {
                        val version = the<org.jlleitschuh.gradle.ktlint.KtlintExtension>().version.get()
                        add(this@subprojects.dependencies.create("com.pinterest.ktlint:ktlint-cli:$version"))
                    }
                }
            val linuxSources = fileTree("src") { include("linux*/**/*.kt") }
            val ktlintLinuxSources by tasks.registering(JavaExec::class) {
                group = "verification"
                description = "Runs ktlint over the Linux source sets, which have no ktlint task on this host"
                onlyIf("the module has Linux sources") { !linuxSources.isEmpty }
                classpath = ktlintCommandLine
                mainClass = "com.pinterest.ktlint.Main"
                workingDir = projectDir
                args("src/linux*/**/*.kt")
            }
            tasks.matching { it.name == "ktlintCheck" }.configureEach { dependsOn(ktlintLinuxSources) }
        }
    }
}

// ---- failed tests say why -------------------------------------------------------------------
// Gradle's default log of a failed test is its name, the exception's class and one frame ("AssertionError at X.kt:69"). The whole
// message and trace belong in the log, for every module and every kind of test.
allprojects {
    tasks.withType<AbstractTestTask>().configureEach {
        testLogging.exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL
    }
}

// ---- the compileSdk an app needs to use a published AAR --------------------------------------
// AGP writes `minCompileSdk` into every AAR (META-INF/com/android/build/gradle/aar-metadata.properties), and an app whose compileSdk is
// lower cannot use the AAR at all. Left alone it is the module's own compileSdk (36), so no app on 34 or 35 could use buffer, nor any
// library that depends on it. It is the floor of what we really need instead: the largest minCompileSdk of the AARs we depend on
// (androidx.startup 1.2.0: 34; androidx.biometric 1.1.0 asks less), and nothing buffer exposes needs an API above it (the platform calls
// that are newer than minSdk are behind a runtime SDK_INT check). One value for every module; `.ci/android-consumer` compiles against exactly
// it and `scripts/AarMetadataCheck.java` fails when a published AAR says anything else. compileSdk stays 36 for our own compilation.
val minCompileSdkOfApps = 34
allprojects {
    pluginManager.withPlugin("com.android.library") {
        extensions.configure<com.android.build.api.dsl.LibraryExtension> {
            defaultConfig.aarMetadata.minCompileSdk = minCompileSdkOfApps
        }
    }
}

// Aggregate detekt run across every module — the entry point CI invokes.
tasks.register("detektAll") {
    description = "Run detekt static analysis across all modules and Kotlin source sets (non-blocking)."
    group = "verification"
    dependsOn(subprojects.map { "${it.path}:detekt" })
    dependsOn("detekt")
}

// Aggregate tasks for convenience
tasks.register("allTests") {
    description = "Run tests for all modules and platforms"
    group = "verification"
    dependsOn(":buffer:allTests", ":buffer-compression:allTests", ":buffer-text:allTests", ":buffer-pool:allTests", ":buffer-testkit:allTests", ":buffer-codec:allTests", ":buffer-codec-schema:test", ":buffer-codec-processor:test", ":buffer-codec-gradle-plugin:test", ":buffer-codec-test:allTests")
}

// Pre-publish gate: superset of `allTests` that also covers Android-host JVM unit tests
// (testDebugUnitTest) and JS browser tests (jsBrowserTest) — the two suites that
// `allTests` skips and that have historically masked Android-only / browser-only bugs
// (e.g. WrapNativeAddressTest JNI lookup, AllocatorLeakSharedTest SharedArrayBuffer + TextDecoder).
// Run before publishToMavenLocal to surface those classes of bug at publish time.
tasks.register("prePublishCheck") {
    description = "allTests + Android-host unit tests + JS browser tests. Run before publishToMavenLocal."
    group = "verification"
    dependsOn("allTests")
    dependsOn(
        // :buffer pins testBuildType = "benchmark", so its only Android-host unit-test
        // task is testBenchmarkUnitTest (AGP 9 no longer generates testDebugUnitTest for it).
        ":buffer:testBenchmarkUnitTest",
        ":buffer-compression:testDebugUnitTest",
        ":buffer-text:testDebugUnitTest",
        ":buffer-pool:testDebugUnitTest",
        ":buffer-testkit:testDebugUnitTest",
        ":buffer-codec:testDebugUnitTest",
    )
    dependsOn(
        ":buffer:jsBrowserTest",
        ":buffer-compression:jsBrowserTest",
        ":buffer-text:jsBrowserTest",
        ":buffer-pool:jsBrowserTest",
        ":buffer-testkit:jsBrowserTest",
        ":buffer-codec:jsBrowserTest",
        ":buffer-codec-test:jsBrowserTest",
    )
}

// Android instrumented variant of prePublishCheck — requires a connected emulator/device.
// Separate task so developers without an emulator aren't blocked by the cheaper gate.
tasks.register("prePublishCheckAndroid") {
    description = "prePublishCheck + Android instrumented tests. Requires a connected emulator/device."
    group = "verification"
    dependsOn("prePublishCheck")
    dependsOn(":buffer:connectedBenchmarkAndroidTest")
    dependsOn(
        ":buffer-compression:connectedDebugAndroidTest",
        ":buffer-codec:connectedDebugAndroidTest",
    )
}

// Every publishToMavenLocal across the repo must run the prePublishCheck gate first,
// so the test suites that historically masked Android-only / browser-only bugs run
// before any artifact lands in the local Maven cache.
subprojects {
    tasks.matching { it.name == "publishToMavenLocal" }.configureEach {
        dependsOn(rootProject.tasks.named("prePublishCheck"))
    }
}

tasks.register("buildAll") {
    description = "Build all modules"
    group = "build"
    dependsOn(":buffer:build", ":buffer-compression:build", ":buffer-text:build", ":buffer-pool:build", ":buffer-testkit:build", ":buffer-codec:build", ":buffer-codec-schema:build", ":buffer-codec-processor:build", ":buffer-codec-gradle-plugin:build", ":buffer-codec-test:build")
}

// minSdk-aware aggregate for Android instrumented tests on a SPECIFIC emulator API level.
//
// Why this exists: AGP's `connectedAndroidTest` does NOT skip a module whose
// `minSdk` exceeds the connected device's API level — it logs
//   "Skipping device '<emu>' for ':module:': minSdkVersion [N] > deviceApiLevel [M]"
//   "> : No compatible devices connected.[TestRunner] FAILED"
// and FAILS the task (there is no AGP flag to turn that into a skip). On the CI
// emulator matrix that means any module with a minSdk above the matrix's lowest
// API level (e.g. an API-21 leg) red-fails the whole leg even though the emulator
// booted fine and every compatible module passed. See PR discussion / the
// `android_integration.yaml` API-21 leg failures.
//
// Fix: schedule only the connected-test tasks for modules whose `minSdk` is <= the
// emulator API level. The level is passed by CI as `-PdeviceApiLevel=<api-level>`
// (the same value as the emulator matrix entry). When the property is absent every
// Android module is included (local `connectedCheck`-style runs against whatever
// device is attached keep their existing all-modules behaviour).
tasks.register("connectedAndroidTestCompatible") {
    description = "Run connectedDebugAndroidTest only for Android modules whose minSdk <= -PdeviceApiLevel (defaults to all modules when unset)."
    group = "verification"

    val deviceApiLevel = (findProperty("deviceApiLevel") as String?)?.toIntOrNull()

    // Android library modules instrumented in CI, paired with the module's declared
    // minSdk (see each module's build.gradle.kts `android { defaultConfig { minSdk } }`).
    // `:buffer` pins testBuildType = "benchmark", so its only connected variant is
    // connectedBenchmarkAndroidTest. It is scheduled here for CORRECTNESS only (pass/fail,
    // ~860 tests incl. the large Parcel round trips): emulator timings are not representative,
    // and the module's runner arguments suppress the androidx.benchmark EMULATOR/LOW-BATTERY
    // errors that would otherwise fail every benchmark. Leaving it out once let an Android
    // compile break and five OOMs go unnoticed.
    // When a new module is added (e.g. buffer-crypto, minSdk 28), add it here with its
    // minSdk so the API-21 leg cleanly skips it instead of failing.
    val androidConnectedTests =
        listOf(
            Triple(":buffer", ":buffer:connectedBenchmarkAndroidTest", 21),
            Triple(":buffer-compression", ":buffer-compression:connectedDebugAndroidTest", 21),
            Triple(":buffer-codec", ":buffer-codec:connectedDebugAndroidTest", 21),
            Triple(":buffer-pool", ":buffer-pool:connectedDebugAndroidTest", 28),
            Triple(":buffer-text", ":buffer-text:connectedDebugAndroidTest", 28),
            // On an emulator without a screen lock the tests of keys bound to the user say that they need one and are reported as skipped.
            Triple(":buffer-crypto", ":buffer-crypto:connectedDebugAndroidTest", 28),
        )

    androidConnectedTests.forEach { (_, testTaskPath, minSdk) ->
        val compatible = deviceApiLevel == null || minSdk <= deviceApiLevel
        if (compatible) {
            dependsOn(testTaskPath)
        } else {
            logger.lifecycle(
                "connectedAndroidTestCompatible: skipping $testTaskPath " +
                    "(minSdk=$minSdk > deviceApiLevel=$deviceApiLevel)",
            )
        }
    }
}

// Copy Dokka output to Docusaurus static directory
tasks.register<Copy>("copyDokkaToDocusaurus") {
    description = "Generate and copy API documentation to Docusaurus"
    group = "documentation"
    dependsOn(":buffer:dokkaGenerateHtml", ":buffer-compression:dokkaGenerateHtml", ":buffer-text:dokkaGenerateHtml", ":buffer-pool:dokkaGenerateHtml", ":buffer-codec:dokkaGenerateHtml", ":buffer-crypto:dokkaGenerateHtml")

    from(layout.projectDirectory.dir("buffer/build/dokka/html")) {
        into("buffer")
    }
    from(layout.projectDirectory.dir("buffer-compression/build/dokka/html")) {
        into("buffer-compression")
    }
    from(layout.projectDirectory.dir("buffer-text/build/dokka/html")) {
        into("buffer-text")
    }
    from(layout.projectDirectory.dir("buffer-pool/build/dokka/html")) {
        into("buffer-pool")
    }
    from(layout.projectDirectory.dir("buffer-codec/build/dokka/html")) {
        into("buffer-codec")
    }
    from(layout.projectDirectory.dir("buffer-crypto/build/dokka/html")) {
        into("buffer-crypto")
    }
    into(layout.projectDirectory.dir("docs/static/api"))
}

// Mocha fails a Node test that takes over 2 s unless told otherwise: a second deadline nobody chose, which a correct test
// crossed on a loaded runner. `runTest` has its own, 60 s, and this one matches it.
subprojects {
    tasks.withType<org.jetbrains.kotlin.gradle.targets.js.testing.KotlinJsTest>().configureEach {
        if (name.endsWith("NodeTest")) useMocha { timeout = "60s" }
    }
}

// One module owns one package (JPMS-ready): fails if two modules declare the same main package. Runs in `check`.
val checkSplitPackages by tasks.registering(Exec::class) {
    group = "verification"
    description = "Fails if two modules declare the same package in main source sets."
    commandLine("python3", layout.projectDirectory.file("scripts/check-split-packages.py").asFile.absolutePath)
    workingDir = layout.projectDirectory.asFile
}
tasks.matching { it.name == "check" }.configureEach { dependsOn(checkSplitPackages) }

// ─── The Java version of every published JVM variant ─────────────────────────────────────────────────
//
// The Kotlin plugin writes no `org.gradle.jvm.version` for a multiplatform module, so a build for Java 11 resolved the jar and failed
// at run time with UnsupportedClassVersionError. With the attribute the resolution fails and names both versions. Only the JVM variants
// say it: the Android variants are chosen by their platform, whatever Java the app compiles for. They say that they are an AAR, as AGP's own
// publications do: a plain Java build asks for no platform, and with the JVM variant refused Gradle would hand it the AAR in silence.
// scripts/check-jvm-version.py reads the published metadata in validate-artifacts.
val minJavaOfJvmJars = 17
allprojects {
    pluginManager.withPlugin("org.jetbrains.kotlin.multiplatform") {
        configurations
            .matching { it.name in setOf("jvmApiElements", "jvmRuntimeElements", "jvmApiElements-published", "jvmRuntimeElements-published") }
            .configureEach { attributes.attribute(TargetJvmVersion.TARGET_JVM_VERSION_ATTRIBUTE, minJavaOfJvmJars) }
        configurations
            .matching { it.name in setOf("releaseApiElements-published", "releaseRuntimeElements-published") }
            .configureEach { attributes.attribute(LibraryElements.LIBRARY_ELEMENTS_ATTRIBUTE, objects.named(LibraryElements::class.java, "aar")) }
    }
}

// ─── Automatic-Module-Name on every published JVM jar ────────────────────────────────────────────────
//
// A consumer on the JPMS module path needs a stable module name per jar; without one the module path derives it from the file
// name (`buffer-jvm-7.0.0.jar` is `buffer.jvm`, a name nobody chose). The name is `com.ditchoom.` + the artifact id with '-' as
// '.', except where the jar's packages say better (a module name is the root package of its jar). Same rule as socket's.
// `checkJarModules` builds the jvm jars and fails when one has no name, two share one, a package is in two jars, or a
// multi-release tier adds a package (scripts/JarModulesCheck.java, self-tested by .github/scripts/tests/jar-modules.test.sh).
val automaticModuleNameOverrides =
    mapOf(
        "buffer-kotlinx-io" to "com.ditchoom.buffer.kotlinxio",
        "buffer-codec-kotlinx-serialization" to "com.ditchoom.buffer.codec.kotlinx",
        "buffer-codec-gradle-plugin" to "com.ditchoom.buffer.codec.gradle",
    )
allprojects {
    val moduleName = automaticModuleNameOverrides[name] ?: ("com.ditchoom." + name.replace("-", "."))
    plugins.withId("maven-publish") {
        tasks.withType(Jar::class).configureEach {
            if (name != "jvmJar" && name != "jar") return@configureEach
            manifest {
                attributes("Automatic-Module-Name" to moduleName)
            }
        }
    }
}

val checkJarModules by tasks.registering(Exec::class) {
    group = "verification"
    description = "Fails when a published jvm jar has no module name, shares one or a package, or a versioned tier adds a package"
    outputs.upToDateWhen { false }
    workingDir = layout.projectDirectory.asFile
}
gradle.projectsEvaluated {
    val jarTasks =
        allprojects
            .filter { it.plugins.hasPlugin("maven-publish") }
            .mapNotNull { p -> (p.tasks.findByName("jvmJar") ?: p.tasks.findByName("jar")) as? Jar }
    checkJarModules.configure {
        dependsOn(jarTasks.map { "${it.project.path}:${it.name}" })
        val jars = jarTasks.map { it.archiveFile.get().asFile.path }
        commandLine(listOf("java", "scripts/JarModulesCheck.java") + jars)
    }
}
