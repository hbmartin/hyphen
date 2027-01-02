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
