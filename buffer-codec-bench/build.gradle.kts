import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import org.jetbrains.kotlin.konan.target.HostManager

// :buffer-codec-bench — JVM-only head-to-head of buffer-codec's GENERATED codecs against a
// hand-written floor and the common generic alternatives (kotlinx.serialization, protobuf-java,
// Wire, Moshi), over streams of many messages. Not published.
//
//   ./gradlew :buffer-codec-bench:jmh -PjmhArgs="Mqtt -f 1 -wi 3 -i 5 -prof gc"
plugins {
    alias(libs.plugins.kotlin.multiplatform)
    alias(libs.plugins.kotlin.allopen)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.kotlinx.benchmark)
    alias(libs.plugins.ksp)
}

group = "com.ditchoom"

allOpen {
    annotation("org.openjdk.jmh.annotations.State")
}

repositories {
    google()
    mavenCentral()
}

val protobufVersion = "4.36.2"
val wireVersion = "7.2.2"
val moshiVersion = "1.15.2"
val kxSerVersion = "1.12.0"

kotlin {
    jvmToolchain(21)
    jvm {
        compilerOptions.jvmTarget.set(JvmTarget.JVM_21)
        compilations.create("benchmark") {
            associateWith(this@jvm.compilations.getByName("main"))
        }
    }
    sourceSets {
        jvmMain {
            kotlin.srcDir(layout.buildDirectory.dir("generated/wire"))
            dependencies {
                implementation(project(":buffer"))
                implementation(project(":buffer-codec"))
                implementation(project(":buffer-compression"))
                implementation(project(":buffer-codec-test"))
                implementation(project(":buffer-kotlinx-io"))
                implementation(project(":buffer-codec-kotlinx-serialization"))
                implementation(project(":buffer-okio"))
                implementation("org.jetbrains.kotlinx:kotlinx-serialization-core:$kxSerVersion")
                implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:$kxSerVersion")
                implementation("org.jetbrains.kotlinx:kotlinx-serialization-json-io:$kxSerVersion")
                implementation("org.jetbrains.kotlinx:kotlinx-serialization-protobuf:$kxSerVersion")
                implementation("com.google.protobuf:protobuf-java:$protobufVersion")
                implementation("com.squareup.wire:wire-runtime:$wireVersion")
                implementation("com.squareup.moshi:moshi:$moshiVersion")
            }
        }
        jvmTest.dependencies {
            implementation(kotlin("test"))
        }
        val jvmBenchmark by getting {
            dependencies {
                implementation(libs.kotlinx.benchmark.runtime)
            }
        }
    }
}

dependencies {
    add("kspJvm", project(":buffer-codec-processor"))
    add("kspJvm", project(":buffer-codec"))
    add("kspJvm", "com.squareup.moshi:moshi-kotlin-codegen:$moshiVersion")
}

// ---- protoc (protobuf-java full + lite) and Wire codegen, generated at build time ---------------
val protoSrc = layout.projectDirectory.dir("src/jvmMain/proto")
val protocOut = layout.buildDirectory.dir("generated/protoc")
val wireOut = layout.buildDirectory.dir("generated/wire")

val protocExe: Configuration by configurations.creating
val wireCompiler: Configuration by configurations.creating
dependencies {
    val classifier =
        when {
            HostManager.hostIsMac && System.getProperty("os.arch") == "aarch64" -> "osx-aarch_64"
            HostManager.hostIsMac -> "osx-x86_64"
            System.getProperty("os.arch") == "aarch64" -> "linux-aarch_64"
            else -> "linux-x86_64"
        }
    protocExe("com.google.protobuf:protoc:$protobufVersion:$classifier@exe")
    wireCompiler("com.squareup.wire:wire-compiler:$wireVersion")
}

val generateProtoc by tasks.registering(Exec::class) {
    inputs.dir(protoSrc)
    inputs.files(protocExe)
    outputs.dir(protocOut)
    doFirst {
        val exe = protocExe.singleFile
        exe.setExecutable(true)
        val out = protocOut.get().asFile
        out.deleteRecursively()
        out.mkdirs()
        commandLine(exe.absolutePath, "--proto_path=${protoSrc.asFile}", "--java_out=${out}", "bench_full.proto")
    }
    // second invocation (lite) in doLast so both land in the same dir
    doLast {
        val out = protocOut.get().asFile
        val r =
            ProcessBuilder(protocExe.singleFile.absolutePath, "--proto_path=${protoSrc.asFile}", "--java_out=lite:$out", "bench_lite.proto")
                .inheritIO()
                .start()
                .waitFor()
        check(r == 0) { "protoc lite failed: $r" }
    }
}

val generateWire by tasks.registering(JavaExec::class) {
    inputs.dir(protoSrc)
    outputs.dir(wireOut)
    classpath = wireCompiler
    mainClass.set("com.squareup.wire.WireCompiler")
    doFirst { wireOut.get().asFile.deleteRecursively() }
    args("--proto_path=${protoSrc.asFile}", "--kotlin_out=${wireOut.get().asFile}", "bench_wire.proto")
}

kotlin.sourceSets.named("jvmMain") { kotlin.srcDir(generateProtoc.map { protocOut.get() }) }

tasks.matching { it.name == "compileKotlinJvm" || it.name == "compileJavaJvm" || it.name.startsWith("kspKotlinJvm") }
    .configureEach { dependsOn(generateProtoc, generateWire) }

benchmark {
    targets {
        register("jvmBenchmark")
    }
}

// The JMH jar is a fat jar WITHOUT Multi-Release: it goes LAST so buffer's MR jar supplies the
// JDK 21 classes (BufferFactory.Default = FFM), as users get them.
//
// Raw JMH over the benchmark jar (for -prof gc / -prof perfasm / -jvmArgsAppend). Example:
//   ./gradlew :buffer-codec-bench:jmh -PjmhArgs="MqttDecode -f 1 -wi 3 -i 5 -prof gc -rf json -rff out.json"
tasks.register<JavaExec>("jmh") {
    group = "benchmark"
    dependsOn("jvmBenchmarkBenchmarkJar")
    val benchmark = kotlin.jvm().compilations.getByName("benchmark")
    classpath = benchmark.runtimeDependencyFiles!! + files(tasks.named("jvmBenchmarkBenchmarkJar").map { it.outputs.files })
    mainClass.set(project.findProperty("jmhMain") as String? ?: "org.openjdk.jmh.Main")
    args = (project.findProperty("jmhArgs") as String?)?.split(" ")?.filter { it.isNotBlank() } ?: emptyList()
    if (project.hasProperty("jmhIgnoreLock")) systemProperty("jmh.ignoreLock", "true")
}

// Prints the bench runtime classpath so rounds can run JMH with plain `java` (no Gradle in the loop).
tasks.register("printBenchClasspath") {
    dependsOn("jvmBenchmarkBenchmarkJar")
    val benchmark = kotlin.jvm().compilations.getByName("benchmark")
    val cp = benchmark.runtimeDependencyFiles!! + files(tasks.named("jvmBenchmarkBenchmarkJar").map { it.outputs.files })
    doLast { println("CP=" + cp.files.joinToString(File.pathSeparator)) }
}

// protoc's Java output compiles with the jvm main Java compilation (Kotlin sees it via the srcDir above).
tasks.named<JavaCompile>("compileJvmMainJava") {
    dependsOn(generateProtoc)
    source(protocOut)
}
