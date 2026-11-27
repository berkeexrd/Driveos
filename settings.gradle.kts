pluginManagement {
    includeBuild("build-logic")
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
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        mavenCentral()
    }
}

enableFeaturePreview("TYPESAFE_PROJECT_ACCESSORS")

rootProject.name = "DriveOS"

include(":app")
include(":automotive")
include(":benchmark")

include(":core:model")
include(":core:designsystem")
include(":core:adaptive")
include(":core:camera")
include(":core:data")
include(":core:map")
include(":core:media")
include(":core:projection")
include(":core:vehicle")

include(":feature:dashboard")
include(":feature:carapp")
