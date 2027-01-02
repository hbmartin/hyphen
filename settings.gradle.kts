pluginManagement {
    repositories {
        google {
            content {
                includeGroupByRegex("com\\.android.*")
                includeGroupByRegex("com\\.google.*")
                includeGroupByRegex("androidx.*")
            }
        }
        mavenCentral()
        gradlePluginPortal()
    }
}
dependencyResolutionManagement {
    repositories {
        google()
        // Robolectric's Android runtime is one file of 165 MB, and Maven Central answers
        // a build server that fetches it on every run with "too many requests". Google's
        // mirror of Maven Central serves the same file. Only this one module comes from it.
        exclusiveContent {
            forRepository {
                maven("https://maven-central.storage-download.googleapis.com/maven2/") {
                    name = "MavenCentralMirror"
                }
            }
            filter { includeModule("org.robolectric", "nativeruntime-dist-compat") }
        }
        mavenCentral()
    }
}

rootProject.name = "Hyphen"

include(":hyphen")
include(":sample:shared")
include(":sample:files")
include(":sample:android")
include(":benchmark")
include(":sample:desktop")
include(":sample:web")
