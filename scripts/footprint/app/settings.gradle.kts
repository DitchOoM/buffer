// -PbufferRepo=<maven repo dir holding the checkout's published artifacts> -PbufferVersion=<its version>
pluginManagement { repositories { google(); gradlePluginPortal(); mavenCentral() } }
dependencyResolutionManagement {
    repositories {
        maven { url = uri(providers.gradleProperty("bufferRepo").get()) }
        google(); mavenCentral()
    }
}
rootProject.name = "fpapp"
