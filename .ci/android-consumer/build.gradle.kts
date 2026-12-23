// The compileSdk guard: a minimal Android APP that compiles with exactly the compileSdk the published AARs ask for (`minCompileSdkOfApps` in
// the root build.gradle.kts, the number every AAR carries as minCompileSdk), minSdk 28, and depends on every module that ships an AAR, as
// PUBLISHED. Assembling it checks the AAR metadata of the whole graph (a dependency that needs a newer compileSdk fails with
// "Dependency ... requires libraries and applications that depend on it to compile against version N or later"), compiles the one source
// file that calls the modules at that number, shrinks with R8 and lints the release build.
//
// Parameterised like .ci/validate-resolution: -PbufferVersion + -PmavenRepoPath point it at the merged maven-local repo in CI.

// AGP's built-in Kotlin compiles this app's source; the build's own Kotlin version, from the root catalog, goes on the build classpath
// first (the one AGP ships is older than the libraries' metadata).
buildscript {
    val kotlinVersion =
        Regex("""(?m)^kotlin\s*=\s*"([^"]+)"""")
            .find(file("../../gradle/libs.versions.toml").readText())
            ?.groupValues
            ?.get(1)
            ?: error("kotlin not found in gradle/libs.versions.toml")
    repositories {
        google()
        mavenCentral()
    }
    dependencies { classpath("org.jetbrains.kotlin:kotlin-gradle-plugin:$kotlinVersion") }
}

plugins {
    id("com.android.application")
}

val bufferVersion = findProperty("bufferVersion") as String? ?: error("pass -PbufferVersion=<version under test>")
val mavenRepoPath = findProperty("mavenRepoPath") as String?

// The compileSdk the AARs ask for: read from the root build, so this app compiles with exactly it and can never drift from it.
val appCompileSdk =
    Regex("""(?m)^val minCompileSdkOfApps\s*=\s*(\d+)""")
        .find(file("../../build.gradle.kts").readText())
        ?.groupValues
        ?.get(1)
        ?.toInt()
        ?: error("minCompileSdkOfApps not found in the root build.gradle.kts")

repositories {
    if (mavenRepoPath != null) {
        maven(url = uri(file(mavenRepoPath)))
    } else {
        mavenLocal()
    }
    google()
    mavenCentral()
}

android {
    namespace = "com.ditchoom.consumer"
    compileSdk = appCompileSdk
    defaultConfig {
        applicationId = "com.ditchoom.consumer"
        minSdk = 28
        targetSdk = appCompileSdk
        versionCode = 1
        versionName = "1"
    }
    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"))
            signingConfig = signingConfigs.getByName("debug")
        }
    }
    lint {
        abortOnError = true
        checkReleaseBuilds = true
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

// The same modules as a JVM program gets them, for checkClassesLink only.
val jvmProgram by configurations.creating {
    isCanBeConsumed = false
    attributes {
        attribute(Usage.USAGE_ATTRIBUTE, objects.named(Usage.JAVA_RUNTIME))
        attribute(Category.CATEGORY_ATTRIBUTE, objects.named(Category.LIBRARY))
        attribute(TargetJvmEnvironment.TARGET_JVM_ENVIRONMENT_ATTRIBUTE, objects.named(TargetJvmEnvironment.STANDARD_JVM))
        attribute(Attribute.of("org.jetbrains.kotlin.platform.type", String::class.java), "jvm")
    }
}

dependencies {
    for (module in listOf(
        "buffer",
        "buffer-compression",
        "buffer-text",
        "buffer-pool",
        "buffer-codec",
        "buffer-crypto",
        "buffer-codec-kotlinx-serialization",
        "buffer-kotlinx-io",
        "buffer-ktor",
        "buffer-okio",
        "buffer-sqldelight",
    )) {
        implementation("com.ditchoom:$module:$bufferVersion")
        jvmProgram("com.ditchoom:$module:$bufferVersion")
    }
}

// Every class of the published modules and of what they depend on links, on Android and on the JVM: the modules are compiled one by one,
// and a class that overrides what another module made final is refused by the runtime at its first use (scripts/ClassLinkCheck.java).
val linkCheck = file("../../scripts/ClassLinkCheck.java").path
val checkAndroidClassesLink by tasks.registering(Exec::class) {
    val classes =
        configurations.named("releaseRuntimeClasspath").map {
            it.incoming.artifactView { attributes.attribute(Attribute.of("artifactType", String::class.java), "android-classes-jar") }.files
        }
    inputs.files(classes)
    val androidJar = androidComponents.sdkComponents.bootClasspath.map { it.first().asFile.path }
    commandLine("java", linkCheck, "--android")
    argumentProviders.add { listOf(androidJar.get()) + classes.get().map { it.path } }
}
val checkJvmClassesLink by tasks.registering(Exec::class) {
    inputs.files(jvmProgram)
    commandLine("java", linkCheck)
    argumentProviders.add { jvmProgram.map { it.path } }
}
tasks.register("checkClassesLink") { dependsOn(checkAndroidClassesLink, checkJvmClassesLink) }
