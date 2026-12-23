// Google's mirror of Maven Central comes first: Central itself often answers GitHub's runners with 429.
pluginManagement {
    repositories {
        maven(url = "https://maven-central.storage-download.googleapis.com/maven2/")
        gradlePluginPortal()
        mavenCentral()
    }
}

dependencyResolutionManagement {
    repositories {
        maven(url = "https://maven-central.storage-download.googleapis.com/maven2/")
        mavenCentral()
        google()
        maven(url = "https://www.jitpack.io")
    }
}

rootProject.name = "ext-run-runtime"
