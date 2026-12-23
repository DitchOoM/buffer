// The smallest app that uses :buffer, shrunk by R8 WITHOUT AGP's default rules (proguard-android-optimize.txt keeps native methods and
// would hide a missing consumer rule). It proves that the rule in buffer's own AAR (buffer/consumer-rules.pro) is enough: with it removed
// the app dies at its first native call with UnsatisfiedLinkError. Never published.
//
//   ./gradlew :buffer-minified-app:assembleRelease --no-scan
//   scripts/minified-app-check.sh <adb serial>      installs it, starts it, reads the answer from the log, uninstalls it
plugins {
    // No version: the build's classpath has AGP already, through the root project's other modules. No Kotlin plugin: the app is Java.
    id("com.android.application")
}

repositories {
    google()
    mavenCentral()
}

android {
    namespace = "com.ditchoom.buffer.minified"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.ditchoom.buffer.minified"
        minSdk = 28
        targetSdk = 36
        versionCode = 1
        versionName = "1"
    }

    buildTypes {
        getByName("release") {
            isMinifyEnabled = true
            // No getDefaultProguardFile: only what the libraries carry and this app's own file.
            proguardFiles("proguard-rules.pro")
            // Signed with the debug key so it can be installed; it is never distributed.
            signingConfig = signingConfigs.getByName("debug")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

dependencies {
    implementation(project(":buffer"))
}
