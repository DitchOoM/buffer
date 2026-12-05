buildscript { repositories { google(); mavenCentral() }; dependencies { classpath("org.jetbrains.kotlin:kotlin-gradle-plugin:2.4.21") } }
plugins { id("com.android.application") version "9.5.1" }
// One scenario = one module combination of the buffer family, R8-shrunk with the same rules a consumer gets.
val scenario = providers.gradleProperty("scenario").get()
val v = providers.gradleProperty("bufferVersion").get()
val coro = "org.jetbrains.kotlinx:kotlinx-coroutines-core:1.11.0"
layout.buildDirectory.set(file("build-$scenario"))
android {
    namespace = "fp.app"
    compileSdk = 37
    defaultConfig { applicationId = "fp.app"; minSdk = 28; targetSdk = 37; versionCode = 1; versionName = "1"
        ndk { abiFilters += "arm64-v8a" } }
    buildTypes { release { isMinifyEnabled = true; isShrinkResources = true
        proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "extra.pro")
        signingConfig = signingConfigs.getByName("debug") } }
    // The probe source: only what the scenario's own modules need (bufferstr adds one text write and read).
    val probe = if (scenario.startsWith("bufferstr")) "bufferstr" else if (scenario == "base") "base" else "buffer"
    sourceSets["main"].kotlin.directories.add("src/$probe/kotlin")
    compileOptions { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
}
fun String.dep() = "com.ditchoom:$this:$v"
dependencies {
    when (scenario) {
        "base" -> {}
        "buffer", "bufferstr" -> implementation("buffer".dep())
        "buffer+codec" -> { implementation("buffer".dep()); implementation("buffer-codec".dep()) }
        "buffer+flow" -> { implementation("buffer".dep()); implementation("buffer-flow".dep()) }
        "buffer+compression" -> { implementation("buffer".dep()); implementation("buffer-compression".dep()) }
        "buffer+crypto" -> { implementation("buffer".dep()); implementation("buffer-crypto".dep()) }
        "all" -> listOf("buffer", "buffer-codec", "buffer-flow", "buffer-compression", "buffer-crypto").forEach { implementation(it.dep()) }
        else -> error("unknown scenario $scenario")
    }
}
