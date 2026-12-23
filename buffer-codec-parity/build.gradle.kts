import org.jetbrains.kotlin.gradle.dsl.JvmTarget

/*
 * The differential parity harness. KSP runs over buffer-codec-test's schema sources with
 * `buffer.codec.lentParity` on, so every `@ProtocolMessage` schema gets its owned codec AND a lent
 * head codec from the same IR; the tests drive both with random values and bytes. A schema the lent
 * path cannot express lands in the ledger (`parity-ledger.txt`), which the test asserts exactly.
 *
 * To point the harness at another repo's schemas (socket's Http3Frame / AlpnUtils / NetCtrlProtocol,
 * mqtt's models), add that repo's schema source directory to `parityRoots` below (or pass
 * `-PparityRoots=dir1,dir2`): their schemas are bridged and ledgered the same way.
 */
plugins {
    alias(libs.plugins.kotlin.multiplatform)
    alias(libs.plugins.ksp)
    alias(libs.plugins.ktlint)
}

repositories {
    google()
    mavenCentral()
}

val parityRoots: List<String> =
    listOf(
        "../buffer-codec-test/src/commonMain/kotlin",
    ) + (
        providers
            .gradleProperty("parityRoots")
            .orNull
            ?.split(',')
            ?.filter { it.isNotBlank() } ?: emptyList()
    )

kotlin {
    jvmToolchain(21)
    jvm {
        // Java 17 is the oldest this jar runs on; its classes are built against that API, so nothing newer is called by accident.
        compilerOptions.jvmTarget.set(JvmTarget.JVM_17)
        compilations.named("main") {
            compileTaskProvider.configure { compilerOptions.freeCompilerArgs.add("-Xjdk-release=17") }
        }
    }
    // Never built: a second target only so commonMain has a metadata compilation for KSP to run
    // on, the way buffer-codec-test generates (common sources cannot see jvm-generated code).
    js { nodejs() }
    sourceSets {
        commonMain {
            parityRoots.forEach { kotlin.srcDir(it) }
            kotlin.srcDir("build/generated/ksp/metadata/commonMain/kotlin")
            dependencies {
                implementation(project(":buffer"))
                implementation(project(":buffer-text"))
                implementation(project(":buffer-codec"))
            }
        }
        jvmMain {
            kotlin.srcDir("../buffer-codec-test/src/jvmMain/kotlin")
        }
        jvmTest.dependencies {
            implementation(kotlin("test"))
        }
    }
}

ksp {
    arg("buffer.codec.lentParity", "true")
}

dependencies {
    add("kspCommonMainMetadata", project(":buffer-codec-processor"))
}

tasks.withType<org.jetbrains.kotlin.gradle.tasks.KotlinCompilationTask<*>>().configureEach {
    if (name != "kspCommonMainKotlinMetadata") dependsOn("kspCommonMainKotlinMetadata")
}

tasks.named<Test>("jvmTest") {
    systemProperty(
        "parity.ledger",
        layout.projectDirectory
            .file("parity-ledger.txt")
            .asFile.absolutePath,
    )
    systemProperty("update.ledger", providers.systemProperty("update.ledger").getOrElse("false"))
}

tasks
    .matching { it.name.startsWith("kspKotlin") }
    .configureEach { dependsOn("kspCommonMainKotlinMetadata") }

ktlint {
    filter {
        // generated harness code and buffer-codec-test's schemas (checked in their own module)
        exclude { it.file.path.contains("/build/") || !it.file.path.contains("/buffer-codec-parity/") }
    }
}

tasks
    .matching { it.name.startsWith("runKtlint") || it.name.startsWith("ktlint") }
    .configureEach { dependsOn("kspCommonMainKotlinMetadata") }

// The js target exists only so a metadata compilation (and its KSP run) exists; it is never built.
tasks.matching { it.name == "compileKotlinJs" }.configureEach { enabled = false }
